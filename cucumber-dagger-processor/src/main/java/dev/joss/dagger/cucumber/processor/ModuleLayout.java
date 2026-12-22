package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.TypeName;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

/**
 * Decides where each user module's bindings are installed: on the root wrapper component, in the
 * per-scenario subcomponent, or split between the two.
 *
 * <p>Every module reachable from the root {@code @Component(modules = ...)} is classified by its
 * module tree (the module plus everything it transitively includes):
 *
 * <ul>
 *   <li><b>Root</b>: the tree declares no {@code @ScenarioScope} binding. The module stays on the
 *       root component, unchanged.
 *   <li><b>Scenario</b>: the tree declares {@code @ScenarioScope} bindings and no other scoped
 *       bindings. The module is installed, unchanged, in the subcomponent.
 *   <li><b>Split</b>: the tree mixes {@code @ScenarioScope} with another scope (e.g.
 *       {@code @Singleton}). The module itself is never installed: its own bindings are delegated
 *       to generated root and scenario modules, and each module it includes is classified in turn.
 * </ul>
 *
 * <p>Within a split module, unscoped and {@code @Reusable} bindings go to the root side unless they
 * need something that only exists per scenario. A root module included by a split module whose
 * bindings need the scenario is split too (or left to the scenario component when a scenario module
 * already includes it), so that its bindings can move as well.
 */
final class ModuleLayout {

  /** Result of {@link #build}. */
  record Result(
      List<TypeElement> scenarioModules,
      List<SplitModule> splitModules,
      Map<TypeName, String> scopedProvisionMethods,
      AnnotationMirror splitRootScope,
      boolean failed) {}

  private enum Kind {
    ROOT,
    SCENARIO,
    SPLIT
  }

  private final ProcessingContext ctx;
  private final Types types;
  private final Elements elements;
  private final Map<TypeElement, Kind> kinds = new HashMap<>();
  private final Map<TypeElement, Set<TypeElement>> treeMemo = new HashMap<>();
  private final Map<TypeElement, List<ExecutableElement>> methodsMemo = new HashMap<>();

  /** Root modules listed on the component; installed by Dagger on the root, unchanged. */
  private final Set<TypeElement> rootListedModules = new LinkedHashSet<>();

  /** Every scenario module (listed, or included by a split module). */
  private final Set<TypeElement> scenarioModules = new LinkedHashSet<>();

  private final Set<TypeElement> listedScenarioModules = new LinkedHashSet<>();

  /** Every module whose tree mixes scopes (listed, or included by a split module). */
  private final Set<TypeElement> splitModules = new LinkedHashSet<>();

  private final Set<TypeElement> listedSplitModules = new LinkedHashSet<>();

  /**
   * Root modules below a split module (directly or through other root modules) that need splitting
   * because one of their bindings needs the scenario, plus every module on the include path down to
   * them.
   */
  private final Set<TypeElement> promotedModules = new LinkedHashSet<>();

  private final Map<TypeName, String> scopedProvisionMethods = new LinkedHashMap<>();
  private boolean failed = false;

  private ModuleLayout(ProcessingContext ctx) {
    this.ctx = ctx;
    this.types = ctx.processingEnv.getTypeUtils();
    this.elements = ctx.processingEnv.getElementUtils();
  }

  /** Lays out the modules listed on the root component. */
  static Result build(
      ProcessingContext ctx, List<TypeMirror> listedModules, TypeElement componentBuilder) {
    ModuleLayout layout = new ModuleLayout(ctx);
    for (TypeMirror listed : listedModules) {
      if (ctx.processingEnv.getTypeUtils().asElement(listed) instanceof TypeElement module) {
        layout.place(module, /* listed= */ true);
      }
    }
    List<SplitModule> splits = layout.planSplits(componentBuilder);
    return new Result(
        List.copyOf(layout.listedScenarioModules),
        splits,
        layout.scopedProvisionMethods,
        layout.splitRootScope(splits),
        layout.failed);
  }

  /**
   * Returns the scope of the first scoped binding installed on the root through a split module (its
   * root-side bindings, or the root modules it includes), e.g. {@code @Singleton}, or {@code null}.
   * A root component that declares no scope takes this one, so those bindings fit it.
   */
  private AnnotationMirror splitRootScope(List<SplitModule> splits) {
    for (SplitModule split : splits) {
      for (ExecutableElement method : split.rootMethods()) {
        AnnotationMirror scope = foreignScopeMirror(method);
        if (scope != null) return scope;
      }
    }
    for (TypeElement include : realRootIncludes()) {
      for (TypeElement member : tree(include)) {
        for (ExecutableElement method : methods(member)) {
          AnnotationMirror scope = foreignScopeMirror(method);
          if (scope != null) return scope;
        }
      }
    }
    return null;
  }

  // ---------------------------------------------------------------------------------------------
  // Classification
  // ---------------------------------------------------------------------------------------------

  /**
   * Places a module listed on the root component, or included by a split module ({@code listed}
   * {@code false}). Modules included by a split module are installed through its generated halves.
   */
  private void place(TypeElement module, boolean listed) {
    switch (kind(module)) {
      case ROOT -> {
        if (listed) rootListedModules.add(module);
      }
      case SCENARIO -> {
        if (listed) listedScenarioModules.add(module);
        if (scenarioModules.add(module)) {
          for (TypeElement member : tree(module)) {
            for (ExecutableElement method : methods(member)) {
              if (isScenarioScoped(method)) addScopedProvisionMethod(method, member);
            }
          }
        }
      }
      case SPLIT -> {
        if (listed) listedSplitModules.add(module);
        if (splitModules.add(module)) {
          for (TypeElement included : directIncludes(module)) place(included, /* listed= */ false);
        }
      }
    }
  }

  private Kind kind(TypeElement module) {
    Kind cached = kinds.get(module);
    if (cached != null) return cached;
    boolean scenario = false;
    boolean foreign = false;
    for (TypeElement member : tree(module)) {
      for (ExecutableElement method : methods(member)) {
        scenario |= isScenarioScoped(method);
        foreign |= foreignScope(method) != null;
      }
    }
    Kind kind = !scenario ? Kind.ROOT : foreign ? Kind.SPLIT : Kind.SCENARIO;
    kinds.put(module, kind);
    return kind;
  }

  /**
   * A split module is never installed, so its includes and subcomponents are re-declared on the
   * generated halves, in its package. Reports a class literal that does not resolve yet (e.g. a
   * module another processor generates in this round), which would be silently lost, and one
   * inherited from a superclass in another package that the split module's package cannot access.
   */
  private void validateDeclarations(TypeElement module) {
    for (TypeElement type : typeHierarchy(ctx, module)) {
      for (String member : List.of("includes", "subcomponents")) {
        if (ctx.annotationUtils.hasUnresolvedClassValue(
            type, ctx.knownTypes.daggerModule, member)) {
          error(
              "Module "
                  + module.getQualifiedName()
                  + " is split between the root and per-scenario components, but its @Module("
                  + member
                  + " = ...) names a class that does not exist yet (for example, one generated"
                  + " by another annotation processor). Declare that "
                  + member
                  + " from a module that is not split.",
              type);
        }
        if (type.equals(module)) continue;
        for (TypeMirror declared :
            ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, member)) {
          if (types.asElement(declared) instanceof TypeElement declaredElement
              && !isAccessibleFrom(declaredElement, module)) {
            error(
                "Module "
                    + module.getQualifiedName()
                    + " is split between the root and per-scenario components, so the "
                    + member
                    + " it inherits from "
                    + type.getQualifiedName()
                    + " are re-declared in its package, but "
                    + declaredElement.getQualifiedName()
                    + " is not accessible there. Make it public.",
                module);
          }
        }
      }
    }
  }

  /** Returns {@code true} if {@code type} can be referenced from {@code module}'s package. */
  private boolean isAccessibleFrom(TypeElement type, TypeElement module) {
    boolean samePackage = elements.getPackageOf(type).equals(elements.getPackageOf(module));
    for (Element current = type;
        current instanceof TypeElement;
        current = current.getEnclosingElement()) {
      Set<Modifier> modifiers = current.getModifiers();
      if (modifiers.contains(Modifier.PRIVATE)) return false;
      if (!modifiers.contains(Modifier.PUBLIC) && !samePackage) return false;
    }
    return true;
  }

  private List<TypeElement> directIncludes(TypeElement module) {
    List<TypeElement> includes = new ArrayList<>();
    for (TypeElement type : typeHierarchy(ctx, module)) {
      for (TypeMirror included :
          ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, "includes")) {
        if (types.asElement(included) instanceof TypeElement includedElement
            && !includes.contains(includedElement)) {
          includes.add(includedElement);
        }
      }
    }
    return includes;
  }

  // ---------------------------------------------------------------------------------------------
  // Split planning
  // ---------------------------------------------------------------------------------------------

  /**
   * A dependency of a binding.
   *
   * @param key the exact key requested (after unwrapping {@code Provider} and {@code Lazy})
   * @param collectionKey the multibinding key it would match, with {@code Map<K, Provider<V>>}
   *     normalised to {@code Map<K, V>}, or {@code null} if it is not a {@code Set} or {@code Map}
   * @param optionalKey for {@code Optional<X>}, the {@code Optional<T>} declaration key it would
   *     match, with {@code Provider}/{@code Lazy} unwrapped from {@code X}; otherwise {@code null}
   * @param type the requested type
   * @param qualified whether the request carries a qualifier
   */
  private record Dependency(
      String key, String collectionKey, String optionalKey, TypeMirror type, boolean qualified) {}

  /** One binding method of one split module (a method inherited by two modules is two sites). */
  private record Site(TypeElement module, ExecutableElement method) {}

  /** Unique keys bound explicitly anywhere: module methods and root builder instances. */
  private final Map<String, Element> explicitKeys = new LinkedHashMap<>();

  /** Unique keys bound only in the per-scenario subcomponent, mapped to their binding. */
  private final Map<String, Element> scenarioKeys = new LinkedHashMap<>();

  /** {@code Optional<T>} keys declared by {@code @BindsOptionalOf} on the root side. */
  private final Set<String> rootOptionalDeclarations = new LinkedHashSet<>();

  /** {@code Optional<T>} keys declared only per scenario, mapped to their declaration. */
  private final Map<String, ExecutableElement> scenarioOptionalDeclarations = new LinkedHashMap<>();

  /** Collection keys contributed or declared by modules installed on the root. */
  private final Set<String> rootInstalledCollections = new LinkedHashSet<>();

  /** Collection keys contributed or declared by modules installed only per scenario. */
  private final Set<String> scenarioOnlyCollections = new LinkedHashSet<>();

  /** Current placement of each split module's bindings; updated as bindings move. */
  private final Map<TypeElement, List<ExecutableElement>> rootSide = new LinkedHashMap<>();

  private final Map<TypeElement, List<ExecutableElement>> scenarioSide = new LinkedHashMap<>();

  /** Collection keys of each split site, computed once. */
  private final Map<Site, Optional<String>> siteCollectionKeys = new HashMap<>();

  /** How many current root-side / scenario-side split bindings contribute to each collection. */
  private final Map<String, Integer> rootSideCollections = new HashMap<>();

  private final Map<String, Integer> scenarioSideCollections = new HashMap<>();

  /** Memo for {@link #injectedTypeNeedsScenario}, keyed by dependency key. */
  private final Map<String, Optional<Element>> injectMemo = new HashMap<>();

  /** {@code @Inject} types being evaluated, to detect cycles. */
  private final Set<String> injectInProgress = new HashSet<>();

  /** Number of times an in-progress {@code @Inject} type was looked up; see the memo rules. */
  private int injectCycleHits = 0;

  /**
   * Assigns each binding of every split module to a side, validates the result and records the
   * scenario provision methods.
   */
  private List<SplitModule> planSplits(TypeElement componentBuilder) {
    if (splitModules.isEmpty() || failed) return List.of();
    planPlacement(componentBuilder);
    while (!failed && promoteRootModulesNeedingScenario()) {
      planPlacement(componentBuilder);
    }
    return finish();
  }

  /** Split modules plus root modules promoted to splits. */
  private Set<TypeElement> allSplitModules() {
    Set<TypeElement> all = new LinkedHashSet<>(splitModules);
    all.addAll(promotedModules);
    return all;
  }

  /** Root modules included by split modules that Dagger installs, unchanged, on the root. */
  private Set<TypeElement> realRootIncludes() {
    Set<TypeElement> includes = new LinkedHashSet<>();
    for (TypeElement split : allSplitModules()) {
      for (TypeElement included : directIncludes(split)) {
        if (kind(included) == Kind.ROOT && !promotedModules.contains(included)) {
          includes.add(included);
        }
      }
    }
    return includes;
  }

  /** Computes which side each split binding goes on, moving bindings until nothing changes. */
  private void planPlacement(TypeElement componentBuilder) {
    explicitKeys.clear();
    scenarioKeys.clear();
    rootOptionalDeclarations.clear();
    scenarioOptionalDeclarations.clear();
    rootInstalledCollections.clear();
    scenarioOnlyCollections.clear();
    rootSide.clear();
    scenarioSide.clear();
    rootSideCollections.clear();
    scenarioSideCollections.clear();
    injectMemo.clear();

    // Modules Dagger installs on the root component; their bindings exist on both sides.
    Set<TypeElement> rootInstalled = new LinkedHashSet<>();
    for (TypeElement module : rootListedModules) rootInstalled.addAll(tree(module));
    for (TypeElement module : realRootIncludes()) rootInstalled.addAll(tree(module));

    Set<TypeElement> scenarioTrees = new LinkedHashSet<>();
    for (TypeElement module : scenarioModules) scenarioTrees.addAll(tree(module));

    Set<TypeElement> allModules = new LinkedHashSet<>(rootInstalled);
    allModules.addAll(scenarioTrees);
    allModules.addAll(allSplitModules());
    for (TypeElement module : allModules) {
      for (ExecutableElement method : methods(module)) {
        bindingKey(method, module).ifPresent(key -> explicitKeys.putIfAbsent(key, method));
      }
    }
    recordBuilderInstances(componentBuilder);

    for (TypeElement module : rootInstalled) {
      for (ExecutableElement method : methods(module)) {
        collectionKey(method, module).ifPresent(rootInstalledCollections::add);
        optionalDeclarationKey(method, module).ifPresent(rootOptionalDeclarations::add);
      }
    }
    for (TypeElement member : scenarioTrees) {
      if (rootInstalled.contains(member)) continue;
      for (ExecutableElement method : methods(member)) {
        bindingKey(method, member).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
        collectionKey(method, member).ifPresent(scenarioOnlyCollections::add);
        optionalDeclarationKey(method, member)
            .ifPresent(key -> scenarioOptionalDeclarations.putIfAbsent(key, method));
      }
    }

    Set<Site> movable = new LinkedHashSet<>();
    for (TypeElement module : allSplitModules()) {
      List<ExecutableElement> root = new ArrayList<>();
      List<ExecutableElement> scenario = new ArrayList<>();
      for (ExecutableElement method : methods(module)) {
        if (isScenarioScoped(method)) {
          scenario.add(method);
          bindingKey(method, module).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
        } else {
          root.add(method);
          // Declarations carry no scope and stay on the root side.
          optionalDeclarationKey(method, module).ifPresent(rootOptionalDeclarations::add);
          if (foreignScope(method) == null && !isDeclaration(method)) {
            movable.add(new Site(module, method));
          }
        }
      }
      rootSide.put(module, root);
      scenarioSide.put(module, scenario);
      root.forEach(m -> count(rootSideCollections, new Site(module, m), 1));
      scenario.forEach(m -> count(scenarioSideCollections, new Site(module, m), 1));
    }

    // Move unscoped bindings that need something only available per scenario, until nothing
    // more moves.
    boolean moved = true;
    while (moved) {
      moved = false;
      for (Site site : new ArrayList<>(movable)) {
        if (!needsScenario(site.method(), site.module())) continue;
        rootSide.get(site.module()).remove(site.method());
        scenarioSide.get(site.module()).add(site.method());
        count(rootSideCollections, site, -1);
        count(scenarioSideCollections, site, 1);
        bindingKey(site.method(), site.module())
            .ifPresent(key -> scenarioKeys.putIfAbsent(key, site.method()));
        // A move only adds per-scenario keys, so positive answers stay valid.
        injectMemo.values().removeIf(Optional::isEmpty);
        movable.remove(site);
        moved = true;
      }
    }
  }

  private boolean needsScenario(ExecutableElement method, TypeElement module) {
    return dependencies(method, module).stream().anyMatch(d -> scenarioProvider(d) != null);
  }

  private void count(Map<String, Integer> counts, Site site, int delta) {
    siteCollectionKeys
        .computeIfAbsent(site, s -> collectionKey(s.method(), s.module()))
        .ifPresent(key -> counts.merge(key, delta, Integer::sum));
  }

  /**
   * Finds root modules below split modules (directly or through other root modules) whose bindings
   * need the scenario. Dagger would install them on the root, where those bindings cannot be
   * resolved, so they are split too, together with every module on the include path down to them (a
   * real module on that path would still install them on the root). A module that a scenario module
   * also installs cannot be split without duplicate bindings, so that is reported.
   *
   * @return {@code true} if anything changed and placement must be recomputed
   */
  private boolean promoteRootModulesNeedingScenario() {
    Set<TypeElement> rootListedTrees = new HashSet<>();
    for (TypeElement module : rootListedModules) rootListedTrees.addAll(tree(module));
    Set<TypeElement> scenarioTrees = new HashSet<>();
    for (TypeElement module : scenarioModules) scenarioTrees.addAll(tree(module));

    Set<TypeElement> belowSplits = new LinkedHashSet<>();
    for (TypeElement include : realRootIncludes()) belowSplits.addAll(tree(include));

    boolean changed = false;
    for (TypeElement candidate : belowSplits) {
      // A module a root-listed module installs is on the root regardless; Dagger reports it.
      if (rootListedTrees.contains(candidate) || promotedModules.contains(candidate)) continue;
      Optional<ExecutableElement> needing =
          methods(candidate).stream().filter(m -> needsScenario(m, candidate)).findFirst();
      if (needing.isEmpty()) continue;
      if (scenarioTrees.contains(candidate)) {
        error(
            "Module "
                + candidate.getQualifiedName()
                + " is included by a module that mixes @ScenarioScope with other scopes, and its"
                + " binding "
                + needing.get().getSimpleName()
                + "() needs a per-scenario binding, but a scenario module also installs it in"
                + " the per-scenario component. It cannot be split without binding its keys"
                + " twice; include it from only one of them.",
            candidate);
        return false;
      }
      for (TypeElement module : belowSplits) {
        if (tree(module).contains(candidate)) changed |= promotedModules.add(module);
      }
    }
    return changed;
  }

  /** Validates the final placement and builds the split modules. */
  private List<SplitModule> finish() {
    // Generated names flatten nesting (Outer.Inner -> Outer_Inner_...), so two modules can collide.
    Map<String, TypeElement> generatedNames = new HashMap<>();
    for (TypeElement module : allSplitModules()) {
      validateDeclarations(module);
      String name = SplitModuleGenerator.rootBindingsName(module).canonicalName();
      TypeElement other = generatedNames.putIfAbsent(name, module);
      if (other != null) {
        error(
            "Modules "
                + other.getQualifiedName()
                + " and "
                + module.getQualifiedName()
                + " are both split between the root and per-scenario components, and"
                + " cucumber-dagger would generate the same delegate module names for them ("
                + name
                + "). Rename one of them.",
            module);
      }
    }
    List<SplitModule> result = new ArrayList<>();
    for (TypeElement module : allSplitModules()) {
      for (ExecutableElement method : rootSide.get(module)) {
        reportScenarioDependency(method, module);
        checkDelegable(method, module);
      }
      for (ExecutableElement method : scenarioSide.get(module)) {
        checkDelegable(method, module);
        if (isScenarioScoped(method)) addScopedProvisionMethod(method, module);
      }
      ExecutableElement constructor = null;
      boolean needsInstance =
          methods(module).stream()
              .anyMatch(m -> !m.getModifiers().contains(Modifier.STATIC) && !isAbstract(m));
      if (needsInstance) {
        constructor = instanceConstructor(module);
        if (constructor != null) reportScenarioDependency(constructor, module);
      }
      List<TypeElement> rootIncludes = new ArrayList<>();
      List<TypeElement> scenarioIncludes = new ArrayList<>();
      List<TypeElement> splitIncludes = new ArrayList<>();
      for (TypeElement included : directIncludes(module)) {
        if (promotedModules.contains(included)) {
          splitIncludes.add(included);
        } else {
          switch (kind(included)) {
            case ROOT -> rootIncludes.add(included);
            case SCENARIO -> scenarioIncludes.add(included);
            case SPLIT -> splitIncludes.add(included);
          }
        }
      }
      result.add(
          new SplitModule(
              module,
              List.copyOf(rootSide.get(module)),
              List.copyOf(scenarioSide.get(module)),
              constructor,
              declaredSubcomponents(module),
              listedSplitModules.contains(module),
              rootIncludes,
              scenarioIncludes,
              splitIncludes));
    }
    return result;
  }

  /**
   * Records the root component builder's {@code @BindsInstance} values as explicit root bindings.
   * Dagger accepts {@code @BindsInstance} on the setter or on its single parameter.
   */
  private void recordBuilderInstances(TypeElement componentBuilder) {
    if (componentBuilder == null) return;
    for (Element member : elements.getAllMembers(componentBuilder)) {
      if (member.getKind() != ElementKind.METHOD) continue;
      ExecutableElement setter = (ExecutableElement) member;
      if (setter.getParameters().size() != 1) continue;
      VariableElement parameter = setter.getParameters().getFirst();
      if (!ctx.annotationUtils.hasAnnotation(setter, ctx.knownTypes.daggerBindsInstance)
          && !ctx.annotationUtils.hasAnnotation(parameter, ctx.knownTypes.daggerBindsInstance)) {
        continue;
      }
      // Resolve against the builder, so a setter inherited from a generic interface gets the
      // concrete parameter type rather than its type variable.
      TypeMirror parameterType =
          ((ExecutableType) types.asMemberOf((DeclaredType) componentBuilder.asType(), setter))
              .getParameterTypes()
              .getFirst();
      Element qualified = isQualified(ctx, parameter) ? parameter : setter;
      explicitKeys.putIfAbsent(key(parameterType, qualified), setter);
    }
  }

  /**
   * Returns the {@code @Module(subcomponents = ...)} declared by {@code module} or its
   * superclasses. They are kept on the generated root-side module when the module is split.
   */
  private List<TypeMirror> declaredSubcomponents(TypeElement module) {
    List<TypeMirror> subcomponents = new ArrayList<>();
    for (TypeElement type : typeHierarchy(ctx, module)) {
      subcomponents.addAll(
          ctx.annotationUtils.getClassArrayValue(
              type, ctx.knownTypes.daggerModule, "subcomponents"));
    }
    return subcomponents;
  }

  /**
   * Reports an error if a root-side binding (or the constructor of a split module) depends on a key
   * that only exists per scenario.
   */
  private void reportScenarioDependency(ExecutableElement element, TypeElement module) {
    for (Dependency dependency : dependencies(element, module)) {
      Element provider = scenarioProvider(dependency);
      if (provider == null) continue;
      String what =
          element.getKind() == ElementKind.CONSTRUCTOR
              ? "The constructor of " + module.getQualifiedName()
              : "Binding " + module.getSimpleName() + "." + element.getSimpleName() + "()";
      String by =
          provider instanceof ExecutableElement method
              ? ((TypeElement) method.getEnclosingElement()).getSimpleName()
                  + "."
                  + method.getSimpleName()
                  + "()"
              : "the @ScenarioScope class " + ((TypeElement) provider).getQualifiedName();
      error(
          what
              + " is installed on the root component but depends on "
              + TypeName.get(dependency.type())
              + ", which is only bound per scenario (by "
              + by
              + "). Make it @ScenarioScope, or remove the dependency.",
          element);
      return;
    }
  }

  /**
   * Returns the binding that makes {@code dependency} available only per scenario, or {@code null}
   * if it is also available on the root component.
   *
   * <p>Dagger re-resolves an unscoped root binding in the subcomponent when its multibindings or
   * {@code @BindsOptionalOf} optionals gain per-scenario contributions, so such dependencies only
   * count as per-scenario when the root has no collection or optional declaration at all.
   */
  private Element scenarioProvider(Dependency dependency) {
    Element provider = scenarioKeys.get(dependency.key());
    if (provider != null) return provider;
    if (dependency.optionalKey() != null) {
      // An explicit binding matches the exact key; a @BindsOptionalOf declaration also supplies the
      // Optional<Provider<T>>, Optional<Lazy<T>> and Optional<Provider<Lazy<T>>> forms.
      if (explicitKeys.containsKey(dependency.key())
          || rootOptionalDeclarations.contains(dependency.optionalKey())) {
        return null;
      }
      return scenarioOptionalDeclarations.get(dependency.optionalKey());
    }
    if (dependency.collectionKey() != null
        && !explicitKeys.containsKey(dependency.key())
        && !collectionOnRoot(dependency.collectionKey())
        && collectionPerScenario(dependency.collectionKey())) {
      return types.asElement(dependency.type());
    }
    if (explicitKeys.containsKey(dependency.key()) || dependency.qualified()) return null;
    return injectedTypeNeedsScenario(dependency).orElse(null);
  }

  private boolean collectionOnRoot(String collectionKey) {
    return rootInstalledCollections.contains(collectionKey)
        || rootSideCollections.getOrDefault(collectionKey, 0) > 0;
  }

  private boolean collectionPerScenario(String collectionKey) {
    return scenarioOnlyCollections.contains(collectionKey)
        || scenarioSideCollections.getOrDefault(collectionKey, 0) > 0;
  }

  /**
   * For a dependency with no explicit binding, follows the type's {@code @Inject} constructor and
   * members, as Dagger does: an unscoped {@code @Inject} class is built in the component that
   * requests it, so it needs the per-scenario component when one of its own dependencies does.
   *
   * <p>Cycles are cut by treating a type that is still being evaluated as not needing the scenario.
   * A negative answer reached that way is provisional, so it is not memoised; a positive answer is
   * always final.
   */
  private Optional<Element> injectedTypeNeedsScenario(Dependency dependency) {
    String memoKey = dependency.key();
    Optional<Element> memoised = injectMemo.get(memoKey);
    if (memoised != null) return memoised;
    if (!injectInProgress.add(memoKey)) {
      injectCycleHits++;
      return Optional.empty();
    }
    int hitsBefore = injectCycleHits;
    Optional<Element> result = Optional.empty();
    try {
      if (dependency.type() instanceof DeclaredType declared
          && declared.asElement() instanceof TypeElement type) {
        ExecutableElement constructor = injectConstructor(type);
        if (constructor != null) {
          if (ctx.annotationUtils.hasAnnotation(type, ctx.knownTypes.scenarioScope)) {
            result = Optional.of(type);
          } else if (foreignScope(type) == null) {
            for (Dependency inner : injectionDependencies(declared, constructor)) {
              Element provider = scenarioProvider(inner);
              if (provider != null) {
                result = Optional.of(provider);
                break;
              }
            }
          }
        }
      }
    } finally {
      injectInProgress.remove(memoKey);
    }
    if (result.isPresent() || injectCycleHits == hitsBefore) injectMemo.put(memoKey, result);
    return result;
  }

  private ExecutableElement injectConstructor(TypeElement type) {
    for (Element enclosed : type.getEnclosedElements()) {
      if (enclosed.getKind() == ElementKind.CONSTRUCTOR && isInjectAnnotated(enclosed)) {
        return (ExecutableElement) enclosed;
      }
    }
    return null;
  }

  /**
   * Dependencies of an {@code @Inject} class: its constructor parameters and the injected fields
   * and methods of the class and every superclass. Dagger injects superclass members through the
   * superclass's own members injector, so package-private members in another package count too; a
   * method overridden further down the hierarchy is skipped.
   */
  private List<Dependency> injectionDependencies(
      DeclaredType declared, ExecutableElement constructor) {
    List<Dependency> result = new ArrayList<>(dependencies(constructor, declared));
    List<DeclaredType> hierarchy = classHierarchy(declared);
    for (int i = 0; i < hierarchy.size(); i++) {
      DeclaredType current = hierarchy.get(i);
      TypeElement currentElement = (TypeElement) current.asElement();
      for (Element member : currentElement.getEnclosedElements()) {
        if (member.getModifiers().contains(Modifier.STATIC) || !isInjectAnnotated(member)) continue;
        if (member.getKind() == ElementKind.FIELD) {
          result.add(dependency(types.asMemberOf(current, member), member));
        } else if (member.getKind() == ElementKind.METHOD
            && !overriddenBelow((ExecutableElement) member, hierarchy.subList(0, i))) {
          result.addAll(dependencies((ExecutableElement) member, current));
        }
      }
    }
    return result;
  }

  /** Returns {@code type} followed by its superclass types, excluding {@code java.lang.Object}. */
  private List<DeclaredType> classHierarchy(DeclaredType type) {
    List<DeclaredType> hierarchy = new ArrayList<>();
    DeclaredType current = type;
    while (current != null
        && !((TypeElement) current.asElement())
            .getQualifiedName()
            .contentEquals("java.lang.Object")) {
      hierarchy.add(current);
      DeclaredType next = null;
      for (TypeMirror supertype : types.directSupertypes(current)) {
        if (supertype instanceof DeclaredType declaredSupertype
            && declaredSupertype.asElement().getKind() == ElementKind.CLASS) {
          next = declaredSupertype;
          break;
        }
      }
      current = next;
    }
    return hierarchy;
  }

  private boolean overriddenBelow(ExecutableElement method, List<DeclaredType> subclasses) {
    for (DeclaredType subclass : subclasses) {
      TypeElement subclassElement = (TypeElement) subclass.asElement();
      for (Element candidate : subclassElement.getEnclosedElements()) {
        if (candidate.getKind() == ElementKind.METHOD
            && elements.overrides((ExecutableElement) candidate, method, subclassElement)) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean isInjectAnnotated(Element element) {
    return ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.jakartaInject)
        || ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.javaxInject);
  }

  /**
   * Reports an error if a binding inherited from another package cannot be called from generated
   * code in the split module's package.
   */
  private void checkDelegable(ExecutableElement method, TypeElement module) {
    if (isAbstract(method) || method.getModifiers().contains(Modifier.PUBLIC)) return;
    if (elements.getPackageOf(method).equals(elements.getPackageOf(module))) return;
    error(
        "Binding method "
            + method.getSimpleName()
            + "() is inherited by "
            + module.getQualifiedName()
            + " from another package and is not public, so it cannot be delegated to when the"
            + " module is split between the root and per-scenario components. Make it public.",
        method);
  }

  /**
   * Returns the single constructor used to create a split module that has instance {@code Provides}
   * methods, or reports an error and returns {@code null}.
   */
  private ExecutableElement instanceConstructor(TypeElement module) {
    List<ExecutableElement> constructors = new ArrayList<>();
    for (Element enclosed : module.getEnclosedElements()) {
      if (enclosed.getKind() == ElementKind.CONSTRUCTOR
          && !enclosed.getModifiers().contains(Modifier.PRIVATE)) {
        constructors.add((ExecutableElement) enclosed);
      }
    }
    if (!module.getModifiers().contains(Modifier.ABSTRACT) && constructors.size() == 1) {
      return constructors.getFirst();
    }
    String reason =
        splitModules.contains(module)
            ? "mixes @ScenarioScope with other scopes"
            : "is included by a module that mixes scopes and has bindings that need the scenario";
    error(
        "Module "
            + module.getQualifiedName()
            + " "
            + reason
            + " and has instance @Provides methods, so cucumber-dagger splits it and creates it once,"
            + " shared between the root and per-scenario components. It must be a non-abstract"
            + " class with exactly one non-private constructor, whose parameters are injected from"
            + " the root component.",
        module);
    return null;
  }

  // ---------------------------------------------------------------------------------------------
  // Keys
  // ---------------------------------------------------------------------------------------------

  /**
   * Returns the unique key a binding method provides, or empty for multibinding contributions and
   * declarations, which do not bind a unique key.
   */
  private Optional<String> bindingKey(ExecutableElement method, TypeElement module) {
    if (isMultibindingContribution(method) || isDeclaration(method)) return Optional.empty();
    return Optional.of(key(memberType(method, module).getReturnType(), method));
  }

  /**
   * Returns the collection key a multibinding method makes available: {@code Set<T>} for {@code
   * IntoSet} and {@code @ElementsIntoSet}, {@code Map<K, V>} for {@code @IntoMap}, and the declared
   * type for {@code @Multibinds}.
   */
  private Optional<String> collectionKey(ExecutableElement method, TypeElement module) {
    TypeMirror returnType = boxed(memberType(method, module).getReturnType());
    if (ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerElementsIntoSet)
        || ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerMultibinds)) {
      return Optional.of(key(normalised(returnType), method));
    }
    if (ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerIntoSet)) {
      TypeElement set = elements.getTypeElement("java.util.Set");
      return Optional.of(key(types.getDeclaredType(set, returnType), method));
    }
    if (ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerIntoMap)) {
      TypeMirror mapKey = mapKeyType(method);
      if (mapKey == null) return Optional.empty();
      TypeElement map = elements.getTypeElement("java.util.Map");
      return Optional.of(key(types.getDeclaredType(map, mapKey, returnType), method));
    }
    return Optional.empty();
  }

  /**
   * Returns the {@code Optional<T>} key a {@code @BindsOptionalOf T} declaration makes available.
   */
  private Optional<String> optionalDeclarationKey(ExecutableElement method, TypeElement module) {
    if (!ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerBindsOptionalOf)) {
      return Optional.empty();
    }
    TypeElement optional = elements.getTypeElement("java.util.Optional");
    TypeMirror valueType = boxed(memberType(method, module).getReturnType());
    return Optional.of(key(types.getDeclaredType(optional, valueType), method));
  }

  /** Returns the map key type declared by the method's {@code @MapKey} annotation. */
  private TypeMirror mapKeyType(ExecutableElement method) {
    for (AnnotationMirror mirror : method.getAnnotationMirrors()) {
      TypeElement annotationType = (TypeElement) mirror.getAnnotationType().asElement();
      for (AnnotationMirror meta : annotationType.getAnnotationMirrors()) {
        if (!types.isSameType(meta.getAnnotationType(), ctx.knownTypes.daggerMapKey.asType())) {
          continue;
        }
        boolean unwrap = true;
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry :
            elements.getElementValuesWithDefaults(meta).entrySet()) {
          if (entry.getKey().getSimpleName().contentEquals("unwrapValue")) {
            unwrap = (Boolean) entry.getValue().getValue();
          }
        }
        if (!unwrap) return annotationType.asType();
        for (Element member : annotationType.getEnclosedElements()) {
          if (member.getKind() == ElementKind.METHOD) {
            return boxed(((ExecutableElement) member).getReturnType());
          }
        }
      }
    }
    return null;
  }

  /** Returns the dependencies of an executable's parameters. */
  private List<Dependency> dependencies(ExecutableElement executable, TypeElement module) {
    return dependencies(executable, (DeclaredType) module.asType());
  }

  private List<Dependency> dependencies(ExecutableElement executable, DeclaredType container) {
    List<Dependency> result = new ArrayList<>();
    List<? extends TypeMirror> parameterTypes =
        ((ExecutableType) types.asMemberOf(container, executable)).getParameterTypes();
    List<? extends VariableElement> parameters = executable.getParameters();
    for (int i = 0; i < parameters.size(); i++) {
      result.add(dependency(parameterTypes.get(i), parameters.get(i)));
    }
    return result;
  }

  /**
   * Builds the dependency for a requested type, unwrapping {@code Provider} and {@code Lazy}.
   * {@code Optional<T>} is kept as is: its availability depends on explicit bindings and
   * {@code @BindsOptionalOf} declarations, not only on {@code T}.
   */
  private Dependency dependency(TypeMirror type, Element annotated) {
    TypeMirror boxedType = boxed(unwrapFramework(type));
    String collectionKey = isCollection(boxedType) ? key(normalised(boxedType), annotated) : null;
    String optionalKey = null;
    if (boxedType instanceof DeclaredType optional
        && rawName(optional).equals("java.util.Optional")
        && optional.getTypeArguments().size() == 1) {
      TypeMirror value = boxed(unwrapFramework(optional.getTypeArguments().getFirst()));
      TypeElement optionalElement = (TypeElement) optional.asElement();
      optionalKey = key(types.getDeclaredType(optionalElement, value), annotated);
    }
    return new Dependency(
        key(boxedType, annotated),
        collectionKey,
        optionalKey,
        boxedType,
        isQualified(ctx, annotated));
  }

  private static final Set<String> FRAMEWORK_TYPES =
      Set.of("jakarta.inject.Provider", "javax.inject.Provider", "dagger.Lazy");

  private static TypeMirror unwrapFramework(TypeMirror type) {
    while (type instanceof DeclaredType declared
        && declared.getTypeArguments().size() == 1
        && FRAMEWORK_TYPES.contains(rawName(declared))) {
      type = declared.getTypeArguments().getFirst();
    }
    return type;
  }

  private static boolean isCollection(TypeMirror type) {
    String raw = rawName(type);
    return raw.equals("java.util.Set") || raw.equals("java.util.Map");
  }

  private static String rawName(TypeMirror type) {
    return type instanceof DeclaredType declared
        ? ((TypeElement) declared.asElement()).getQualifiedName().toString()
        : "";
  }

  /**
   * Returns a canonical key: the qualifiers, each rendered from its type and all its values
   * (defaults included, sorted by member name), followed by the boxed type.
   */
  private String key(TypeMirror type, Element annotated) {
    String qualifiers =
        qualifiers(ctx, annotated).stream()
            .map(this::canonical)
            .sorted()
            .collect(Collectors.joining(" "));
    return (qualifiers + " " + TypeName.get(boxed(type))).trim();
  }

  private String canonical(AnnotationMirror mirror) {
    String values =
        elements.getElementValuesWithDefaults(mirror).entrySet().stream()
            .map(e -> e.getKey().getSimpleName() + "=" + e.getValue())
            .sorted()
            .collect(Collectors.joining(", "));
    return "@"
        + ((TypeElement) mirror.getAnnotationType().asElement()).getQualifiedName()
        + "("
        + values
        + ")";
  }

  /**
   * Normalises a multibinding request: {@code Map<K, Provider<V>>} asks for the same map
   * multibinding as {@code Map<K, V>}. Only used to match collections, never for unique keys.
   */
  private TypeMirror normalised(TypeMirror type) {
    if (type instanceof DeclaredType declared
        && rawName(type).equals("java.util.Map")
        && declared.getTypeArguments().size() == 2
        && declared.getTypeArguments().get(1) instanceof DeclaredType value
        && value.getTypeArguments().size() == 1
        && FRAMEWORK_TYPES.contains(rawName(value))) {
      return types.getDeclaredType(
          (TypeElement) declared.asElement(),
          declared.getTypeArguments().getFirst(),
          value.getTypeArguments().getFirst());
    }
    return type;
  }

  private TypeMirror boxed(TypeMirror type) {
    return type.getKind().isPrimitive()
        ? types.boxedClass(types.getPrimitiveType(type.getKind())).asType()
        : type;
  }

  private ExecutableType memberType(ExecutableElement executable, TypeElement module) {
    return (ExecutableType) types.asMemberOf((DeclaredType) module.asType(), executable);
  }

  // ---------------------------------------------------------------------------------------------
  // Binding method predicates
  // ---------------------------------------------------------------------------------------------

  private boolean isScenarioScoped(ExecutableElement method) {
    return ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.scenarioScope);
  }

  /** Returns the element's scope if it is neither {@code @ScenarioScope} nor {@code @Reusable}. */
  private TypeElement foreignScope(Element element) {
    AnnotationMirror scope = foreignScopeMirror(element);
    return scope == null ? null : (TypeElement) scope.getAnnotationType().asElement();
  }

  private AnnotationMirror foreignScopeMirror(Element element) {
    for (AnnotationMirror scope :
        ctx.annotationUtils.findMetaAnnotatedWithAny(
            element.getAnnotationMirrors(),
            ctx.knownTypes.jakartaScope,
            ctx.knownTypes.javaxScope)) {
      TypeElement scopeType = (TypeElement) scope.getAnnotationType().asElement();
      if (scopeType.equals(ctx.knownTypes.scenarioScope)
          || scopeType.equals(ctx.knownTypes.daggerReusable)) continue;
      return scope;
    }
    return null;
  }

  private boolean isDeclaration(ExecutableElement method) {
    return ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerBindsOptionalOf)
        || ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerMultibinds);
  }

  private boolean isMultibindingContribution(ExecutableElement method) {
    return ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerIntoSet)
        || ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerIntoMap)
        || ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerElementsIntoSet);
  }

  private static boolean isAbstract(ExecutableElement method) {
    return method.getModifiers().contains(Modifier.ABSTRACT);
  }

  /**
   * Adds a provision method for an unqualified {@code @ScenarioScope} binding. Qualified bindings
   * are reachable by Dagger via step-definition {@code @Inject} constructors; an unqualified
   * provision method for them would be a missing binding, and the {@code Class<?>}-keyed resolver
   * dispatch could not address them anyway. Multibinding contributions bind no unique key, so they
   * get none either.
   *
   * <p>The return type is resolved as a member of {@code module}, so a method inherited from a
   * generic superclass (e.g. {@code T provide()} in {@code Base<T>}) yields the specialised type.
   */
  private void addScopedProvisionMethod(ExecutableElement method, TypeElement module) {
    if (isQualified(ctx, method) || isMultibindingContribution(method)) return;
    TypeMirror returnType = memberType(method, module).getReturnType();
    String methodName =
        types.asElement(returnType) instanceof TypeElement returnTypeElement
            ? NamingStrategy.provisionMethodName(returnTypeElement)
            : method.getSimpleName().toString();
    scopedProvisionMethods.putIfAbsent(TypeName.get(returnType), methodName);
  }

  private void error(String message, Element element) {
    ctx.messager().printMessage(Diagnostic.Kind.ERROR, message, element);
    failed = true;
  }

  // ---------------------------------------------------------------------------------------------
  // Module scanning (memoised per layout)
  // ---------------------------------------------------------------------------------------------

  private Set<TypeElement> tree(TypeElement module) {
    return treeMemo.computeIfAbsent(module, m -> moduleTree(ctx, m));
  }

  private List<ExecutableElement> methods(TypeElement module) {
    return methodsMemo.computeIfAbsent(module, m -> bindingMethods(ctx, m));
  }

  /**
   * Returns {@code module} followed by every module it transitively includes. As in Dagger, the
   * {@code includes} of a module's superclasses count as its own; the superclasses themselves are
   * not added to the tree.
   */
  static Set<TypeElement> moduleTree(ProcessingContext ctx, TypeElement module) {
    Set<TypeElement> tree = new LinkedHashSet<>();
    List<TypeElement> pending = new ArrayList<>(List.of(module));
    while (!pending.isEmpty()) {
      TypeElement current = pending.removeLast();
      if (!tree.add(current)) continue;
      for (TypeElement type : typeHierarchy(ctx, current)) {
        for (TypeMirror included :
            ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, "includes")) {
          if (ctx.processingEnv.getTypeUtils().asElement(included)
              instanceof TypeElement includedElement) {
            pending.add(includedElement);
          }
        }
      }
    }
    return tree;
  }

  /**
   * Returns the binding methods ({@code @Provides}, {@code @Binds}, {@code @BindsOptionalOf},
   * {@code @Multibinds}) that are members of {@code module}: declared on it, or inherited from a
   * superclass or interface. As in Dagger, inherited members that {@code module} cannot access
   * (private, or package-private in another package) are skipped.
   */
  static List<ExecutableElement> bindingMethods(ProcessingContext ctx, TypeElement module) {
    List<ExecutableElement> methods = new ArrayList<>();
    for (Element member : ctx.processingEnv.getElementUtils().getAllMembers(module)) {
      if (member.getKind() != ElementKind.METHOD) continue;
      if (!ctx.annotationUtils.hasAnnotation(member, ctx.knownTypes.daggerProvides)
          && !ctx.annotationUtils.hasAnnotation(member, ctx.knownTypes.daggerBinds)
          && !ctx.annotationUtils.hasAnnotation(member, ctx.knownTypes.daggerBindsOptionalOf)
          && !ctx.annotationUtils.hasAnnotation(member, ctx.knownTypes.daggerMultibinds)) continue;
      if (!isAccessibleFrom(ctx, member, module)) continue;
      methods.add((ExecutableElement) member);
    }
    return methods;
  }

  private static boolean isAccessibleFrom(
      ProcessingContext ctx, Element member, TypeElement module) {
    if (member.getEnclosingElement().equals(module)) return true;
    Set<Modifier> modifiers = member.getModifiers();
    if (modifiers.contains(Modifier.PRIVATE)) return false;
    if (modifiers.contains(Modifier.PUBLIC) || modifiers.contains(Modifier.PROTECTED)) return true;
    // Interface members are implicitly public; other package-private members need the same package.
    if (member.getEnclosingElement().getKind() == ElementKind.INTERFACE) return true;
    Elements elements = ctx.processingEnv.getElementUtils();
    return elements.getPackageOf(member).equals(elements.getPackageOf(module));
  }

  /** Returns {@code type} followed by its superclasses, excluding {@code java.lang.Object}. */
  static List<TypeElement> typeHierarchy(ProcessingContext ctx, TypeElement type) {
    List<TypeElement> hierarchy = new ArrayList<>();
    for (TypeElement current = type;
        current != null && !current.getQualifiedName().contentEquals("java.lang.Object");
        current =
            current.getSuperclass().getKind() == TypeKind.DECLARED
                ? (TypeElement) ctx.processingEnv.getTypeUtils().asElement(current.getSuperclass())
                : null) {
      hierarchy.add(current);
    }
    return hierarchy;
  }

  /** Returns the qualifier annotations ({@code jakarta} or {@code javax}) on {@code element}. */
  static List<AnnotationMirror> qualifiers(ProcessingContext ctx, Element element) {
    return ctx.annotationUtils.findMetaAnnotatedWithAny(
        element.getAnnotationMirrors(),
        ctx.knownTypes.jakartaQualifier,
        ctx.knownTypes.javaxQualifier);
  }

  static boolean isQualified(ProcessingContext ctx, Element element) {
    return !qualifiers(ctx, element).isEmpty();
  }
}
