package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.TypeName;
import com.sun.source.tree.Tree;
import com.sun.source.util.Trees;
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
 * <p>Within a split module, unscoped and {@code @Reusable} bindings, and declared subcomponents, go
 * to the root side unless they need something that only exists per scenario. A root module below a
 * split module whose bindings need the scenario is split too (or reported, when a scenario module
 * also installs it), together with every module on the include path down to it, so that its
 * bindings can move as well.
 */
final class ModuleLayout {

  /**
   * Result of {@link #build}.
   *
   * @param splitRootScopes the distinct scopes of scoped bindings installed on the root through
   *     split modules, which a root component that declares no scope must take
   * @param modulesNotOnRoot modules the wrapper never installs on the root component (split
   *     modules, and every module only installed per scenario); a builder setter for them is
   *     dropped
   * @param deferred whether a class literal does not resolve yet and processing should be retried
   *     in a later round
   */
  record Result(
      List<TypeElement> scenarioModules,
      List<SplitModule> splitModules,
      Map<TypeName, String> scopedProvisionMethods,
      List<AnnotationMirror> splitRootScopes,
      Set<TypeElement> modulesNotOnRoot,
      boolean deferred,
      boolean failed) {

    private static Result deferredResult() {
      return new Result(List.of(), List.of(), Map.of(), List.of(), Set.of(), true, false);
    }

    private static Result failedResult() {
      return new Result(List.of(), List.of(), Map.of(), List.of(), Set.of(), false, true);
    }
  }

  private enum Kind {
    ROOT,
    SCENARIO,
    SPLIT
  }

  private final ProcessingContext ctx;
  private final String ownModule;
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

  private ModuleLayout(ProcessingContext ctx, String ownModule) {
    this.ctx = ctx;
    this.ownModule = ownModule;
    this.types = ctx.processingEnv.getTypeUtils();
    this.elements = ctx.processingEnv.getElementUtils();
  }

  /** Lays out the modules listed on the root component. */
  static Result build(
      ProcessingContext ctx,
      TypeElement rootComponent,
      List<TypeMirror> listedModules,
      TypeElement componentBuilder) {
    ModuleLayout layout = new ModuleLayout(ctx, ownModuleName(ctx, rootComponent));
    List<TypeElement> listed = new ArrayList<>();
    for (TypeMirror mirror : listedModules) {
      if (ctx.processingEnv.getTypeUtils().asElement(mirror) instanceof TypeElement module
          && !layout.isOwnModule(module)) {
        listed.add(module);
      }
    }
    // Modules are laid out by everything they include and every type their bindings use, so a
    // type that only resolves in a later round (e.g. one another processor generates) could change
    // the layout, and generated code cannot name it yet. Wait for it, as Dagger does.
    Element pending = layout.findUnresolvedType(rootComponent, listed, componentBuilder);
    if (pending != null) {
      if (ctx.mayDefer) return Result.deferredResult();
      layout.reportUnresolved(rootComponent, pending);
      return Result.failedResult();
    }
    for (TypeElement module : listed) layout.place(module, /* listed= */ true);
    List<SplitModule> splits = layout.planSplits(componentBuilder);
    // Placement also follows @Inject classes and subcomponent graphs, which can use types that do
    // not exist yet either. Errors already reported stand: retrying would report them again.
    if (layout.firstUnresolved != null && !layout.failed) {
      if (ctx.mayDefer) return Result.deferredResult();
      // Generating now would put the wrapper in the final round, which Dagger never processes.
      layout.reportUnresolved(rootComponent, layout.firstUnresolved);
      return Result.failedResult();
    }
    return new Result(
        List.copyOf(layout.listedScenarioModules),
        splits,
        layout.scopedProvisionMethods,
        layout.splitRootScopes(splits),
        layout.modulesNotOnRoot(),
        false,
        layout.failed);
  }

  /**
   * Returns the first element whose types the layout reads that does not resolve yet, or {@code
   * null}: a class literal in the component's {@code modules} or a module's {@code includes} or
   * {@code subcomponents}, a binding method's or module constructor's signature, or a builder
   * setter's parameter.
   */
  private Element findUnresolvedType(
      TypeElement rootComponent, List<TypeElement> listed, TypeElement componentBuilder) {
    if (hasUnresolvedClassLiteral(rootComponent, ctx.knownTypes.daggerComponent, "modules")) {
      return rootComponent;
    }
    Set<TypeElement> all = new LinkedHashSet<>();
    for (TypeElement module : listed) all.addAll(tree(module));
    for (TypeElement module : all) {
      Element unresolved = unresolvedTypeIn(module);
      if (unresolved != null) return unresolved;
    }
    return componentBuilder == null ? null : unresolvedMethodIn(componentBuilder);
  }

  /**
   * Returns the first element of {@code module} that refers to a type that does not resolve yet, or
   * {@code null}: its superclass, an {@code includes} or {@code subcomponents} class literal, or a
   * binding method's or constructor's signature.
   */
  private Element unresolvedTypeIn(TypeElement module) {
    for (TypeElement type : typeHierarchy(ctx, module)) {
      // typeHierarchy stops at a superclass that does not resolve, missing its bindings, and a
      // generic superclass's type arguments end up in the inherited signatures.
      if (isUnresolved(type.getSuperclass())) return type;
      if (hasUnresolvedClassLiteral(type, ctx.knownTypes.daggerModule, "includes")
          || hasUnresolvedClassLiteral(type, ctx.knownTypes.daggerModule, "subcomponents")) {
        return type;
      }
    }
    for (ExecutableElement method : methods(module)) {
      if (hasUnresolvedSignature(method)) return method;
    }
    for (Element enclosed : module.getEnclosedElements()) {
      if (enclosed.getKind() == ElementKind.CONSTRUCTOR
          && hasUnresolvedSignature((ExecutableElement) enclosed)) {
        return enclosed;
      }
    }
    return null;
  }

  /**
   * Returns the first method of {@code type} (a component or subcomponent creator) that does not
   * resolve.
   */
  private Element unresolvedMethodIn(TypeElement type) {
    for (Element member : elements.getAllMembers(type)) {
      if (member.getKind() == ElementKind.METHOD
          && hasUnresolvedSignature((ExecutableElement) member)) {
        return member;
      }
    }
    return null;
  }

  private void reportUnresolved(TypeElement rootComponent, Element element) {
    error(
        "cucumber-dagger cannot lay out the modules of "
            + rootComponent.getQualifiedName()
            + ": "
            + describeLocation(element)
            + " refers to a type that does not exist. Check that the class is on the classpath,"
            + " or that the annotation processor that generates it runs.",
        element);
  }

  /**
   * Records that placement reached {@code element}, which uses a type that does not resolve yet.
   */
  private void sawUnresolved(Element element) {
    if (firstUnresolved == null) firstUnresolved = element;
  }

  private static String ownModuleName(ProcessingContext ctx, TypeElement rootComponent) {
    return ctx.processingEnv.getElementUtils().getPackageOf(rootComponent).getQualifiedName()
        + ".CucumberDaggerModule";
  }

  /**
   * Whether {@code module} is {@code CucumberDaggerModule}, this processor's own output, which the
   * user may list or include. It binds nothing the layout needs, and it refers to types generated
   * only after the layout, so the layout ignores it.
   */
  private boolean isOwnModule(TypeElement module) {
    return module.getQualifiedName().contentEquals(ownModule);
  }

  /**
   * Returns {@code true} unless {@code rootComponent}'s modules provably never name {@code
   * CucumberDaggerModule}: none of the unresolved class literals in its {@code modules}, or in the
   * {@code includes} of the modules reached so far, is written as that name in source. Used while
   * deferring, as a component waiting for a module only this processor generates would wait
   * forever; otherwise generating it early would leave it behind, referring to types never
   * generated, if the build then fails.
   */
  static boolean mayNameOwnModule(ProcessingContext ctx, TypeElement rootComponent) {
    Trees trees;
    try {
      trees = Trees.instance(ctx.processingEnv);
    } catch (IllegalArgumentException | LinkageError e) {
      return true; // Not javac: the source cannot be read.
    }
    String simpleName = "CucumberDaggerModule";
    List<Element> annotated = new ArrayList<>(List.of(rootComponent));
    for (TypeMirror module :
        ctx.annotationUtils.getClassArrayValue(
            rootComponent, ctx.knownTypes.daggerComponent, "modules")) {
      if (ctx.processingEnv.getTypeUtils().asElement(module) instanceof TypeElement element) {
        for (TypeElement member : moduleTree(ctx, element)) {
          annotated.addAll(typeHierarchy(ctx, member));
        }
      }
    }
    for (Element element : annotated) {
      for (AnnotationMirror annotation : element.getAnnotationMirrors()) {
        TypeElement type = (TypeElement) annotation.getAnnotationType().asElement();
        String member =
            type.equals(ctx.knownTypes.daggerComponent)
                ? "modules"
                : type.equals(ctx.knownTypes.daggerModule) ? "includes" : null;
        if (member == null
            || ctx.annotationUtils.unresolvedClassValues(element, type, member).isEmpty()) {
          continue;
        }
        Tree source = trees.getTree(element, annotation);
        if (source == null || source.toString().contains(simpleName)) return true;
      }
    }
    return false;
  }

  private boolean hasUnresolvedClassLiteral(
      Element element, TypeElement annotation, String member) {
    return !ctx.annotationUtils.unresolvedClassValues(element, annotation, member).isEmpty();
  }

  private static boolean hasUnresolvedSignature(ExecutableElement executable) {
    if (isUnresolved(executable.getReturnType())) return true;
    for (VariableElement parameter : executable.getParameters()) {
      if (isUnresolved(parameter.asType())) return true;
    }
    return executable.getThrownTypes().stream().anyMatch(ModuleLayout::isUnresolved);
  }

  /** Returns {@code true} if {@code type}, or a type it is built from, does not resolve. */
  private static boolean isUnresolved(TypeMirror type) {
    return switch (type.getKind()) {
      case ERROR -> true;
      case ARRAY -> isUnresolved(((javax.lang.model.type.ArrayType) type).getComponentType());
      case DECLARED ->
          ((DeclaredType) type).getTypeArguments().stream().anyMatch(ModuleLayout::isUnresolved);
      case WILDCARD -> {
        javax.lang.model.type.WildcardType wildcard = (javax.lang.model.type.WildcardType) type;
        yield (wildcard.getExtendsBound() != null && isUnresolved(wildcard.getExtendsBound()))
            || (wildcard.getSuperBound() != null && isUnresolved(wildcard.getSuperBound()));
      }
      default -> false;
    };
  }

  private String describeLocation(Element element) {
    return switch (element.getKind()) {
      case METHOD ->
          "method "
              + ((TypeElement) element.getEnclosingElement()).getQualifiedName()
              + "."
              + element.getSimpleName()
              + "()";
      case CONSTRUCTOR ->
          "the constructor of " + ((TypeElement) element.getEnclosingElement()).getQualifiedName();
      case FIELD ->
          "field "
              + ((TypeElement) element.getEnclosingElement()).getQualifiedName()
              + "."
              + element.getSimpleName();
      case PARAMETER ->
          "parameter "
              + element.getSimpleName()
              + " of "
              + describeLocation(element.getEnclosingElement());
      default -> {
        TypeElement type = (TypeElement) element;
        yield isUnresolved(type.getSuperclass())
            ? "the superclass of " + type.getQualifiedName()
            : ctx.annotationUtils.hasAnnotation(type, ctx.knownTypes.daggerSubcomponent)
                ? "the @Subcomponent annotation of " + type.getQualifiedName()
                : "the @Module or @Component annotation of " + type.getQualifiedName();
      }
    };
  }

  /**
   * Returns the distinct scopes of the scoped bindings installed on the root through split modules
   * (their root-side bindings, or the root modules they include), e.g. {@code @Singleton}. A root
   * component that declares no scope takes all of them, so those bindings fit it.
   */
  private List<AnnotationMirror> splitRootScopes(List<SplitModule> splits) {
    Map<TypeElement, AnnotationMirror> scopes = new LinkedHashMap<>();
    for (SplitModule split : splits) {
      for (ExecutableElement method : split.rootMethods()) addForeignScope(method, scopes);
    }
    for (TypeElement include : realRootIncludes()) {
      for (TypeElement member : tree(include)) {
        for (ExecutableElement method : methods(member)) addForeignScope(method, scopes);
      }
    }
    return List.copyOf(scopes.values());
  }

  private void addForeignScope(Element element, Map<TypeElement, AnnotationMirror> scopes) {
    AnnotationMirror scope = foreignScope(element);
    if (scope != null) scopes.putIfAbsent(annotationType(scope), scope);
  }

  /**
   * Returns the modules the wrapper never installs on the root: split modules, and modules only
   * installed in the per-scenario subcomponent.
   */
  private Set<TypeElement> modulesNotOnRoot() {
    Set<TypeElement> onRoot = new HashSet<>();
    for (TypeElement module : rootListedModules) onRoot.addAll(tree(module));
    for (TypeElement module : realRootIncludes()) onRoot.addAll(tree(module));
    Set<TypeElement> notOnRoot = new LinkedHashSet<>(allSplitModules());
    for (TypeElement module : scenarioModules) notOnRoot.addAll(tree(module));
    notOnRoot.removeAll(onRoot);
    return notOnRoot;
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
   * generated halves, in its package. Reports one that the generated modules cannot reference, such
   * as a package-private module inherited from a superclass in another package.
   */
  private void validateDeclarations(TypeElement module, Set<TypeElement> allSplitModules) {
    for (TypeElement type : typeHierarchy(ctx, module)) {
      for (String member : List.of("includes", "subcomponents")) {
        for (TypeMirror declared :
            ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, member)) {
          // A split include is only named by its own halves, generated in its package, so the
          // including module's halves just need those public halves.
          if (!(types.asElement(declared) instanceof TypeElement declaredElement)
              || isReferenceableFrom(declaredElement, module)
              || (member.equals("includes")
                  && allSplitModules.contains(declaredElement)
                  && isReferenceableFrom(declaredElement, declaredElement))) {
            continue;
          }
          String source =
              type.equals(module)
                  ? "its " + member + " are re-declared on generated modules in its package"
                  : "the "
                      + member
                      + " it inherits from "
                      + type.getQualifiedName()
                      + " are re-declared in its package";
          error(
              "Module "
                  + module.getQualifiedName()
                  + " is split between the root and per-scenario components, so "
                  + source
                  + ", but "
                  + declaredElement.getQualifiedName()
                  + " is not accessible there. Make it public.",
              module);
        }
      }
    }
  }

  /**
   * Returns {@code true} if {@code type} can be referenced from generated code in {@code module}'s
   * package, which is not a subclass of anything.
   */
  private boolean isReferenceableFrom(TypeElement type, TypeElement module) {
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
    return declaredTypes(module, "includes");
  }

  /**
   * Returns the {@code @Module(subcomponents = ...)} declared by {@code module} or its
   * superclasses.
   */
  private List<TypeElement> declaredSubcomponents(TypeElement module) {
    return declaredTypes(module, "subcomponents");
  }

  private final Map<String, List<TypeElement>> declaredTypesMemo = new HashMap<>();

  private List<TypeElement> declaredTypes(TypeElement module, String member) {
    return declaredTypesMemo.computeIfAbsent(
        member + " " + module.getQualifiedName(), _k -> scanDeclaredTypes(module, member));
  }

  private List<TypeElement> scanDeclaredTypes(TypeElement module, String member) {
    List<TypeElement> declared = new ArrayList<>();
    for (TypeElement type : typeHierarchy(ctx, module)) {
      for (TypeMirror mirror :
          ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, member)) {
        if (types.asElement(mirror) instanceof TypeElement element
            && !isOwnModule(element)
            && !declared.contains(element)) {
          declared.add(element);
        }
      }
    }
    return declared;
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

  /** One subcomponent declared by one split module. */
  private record SubcomponentSite(TypeElement module, TypeElement subcomponent) {}

  /** Unique keys bound explicitly anywhere: module methods and root builder instances. */
  private final Set<String> explicitKeys = new LinkedHashSet<>();

  /**
   * Unique keys bound only in the per-scenario subcomponent, mapped to their binding (a method, a
   * {@code @ScenarioScope} class, or a subcomponent whose creator is only available per scenario).
   */
  private final Map<String, Element> scenarioKeys = new LinkedHashMap<>();

  /** {@code Optional<T>} keys declared by {@code @BindsOptionalOf} on the root side. */
  private final Set<String> rootOptionalDeclarations = new LinkedHashSet<>();

  /** {@code Optional<T>} keys declared only per scenario, mapped to their declaration. */
  private final Map<String, ExecutableElement> scenarioOptionalDeclarations = new LinkedHashMap<>();

  /** Collection keys contributed or declared by modules installed on the root. */
  private final Set<String> rootInstalledCollections = new LinkedHashSet<>();

  /**
   * Collection keys contributed or declared per scenario (by scenario modules, or by scenario-side
   * split bindings), mapped to the first contributing binding.
   */
  private final Map<String, Element> scenarioCollections = new LinkedHashMap<>();

  /** Current placement of each split module's bindings; updated as bindings move. */
  private final Map<TypeElement, List<ExecutableElement>> rootSide = new LinkedHashMap<>();

  private final Map<TypeElement, List<ExecutableElement>> scenarioSide = new LinkedHashMap<>();

  /** Current placement of each split module's declared subcomponents. */
  private final Map<TypeElement, List<TypeElement>> rootSubcomponents = new LinkedHashMap<>();

  private final Map<TypeElement, List<TypeElement>> scenarioSubcomponents = new LinkedHashMap<>();

  /** Collection keys and dependencies of each split site, computed once. */
  private final Map<Site, Optional<String>> siteCollectionKeys = new HashMap<>();

  private final Map<Site, List<Dependency>> siteDependencies = new HashMap<>();

  /** How many current root-side split bindings contribute to each collection. */
  private final Map<String, Integer> rootSideCollections = new HashMap<>();

  /** Memo for {@link #injectedTypeNeedsScenario}, keyed by dependency key. */
  private final Map<String, Optional<Element>> injectMemo = new HashMap<>();

  /**
   * Keys visited by the {@code @Inject} walk in progress; see {@link #injectedTypeNeedsScenario}.
   */
  private final Set<String> injectWalk = new HashSet<>();

  /**
   * The first element placement reached that uses a type that does not resolve yet (in an
   * {@code @Inject} class or a subcomponent graph), so its answer may change once the type is
   * generated.
   */
  private Element firstUnresolved;

  /** Errors already reported, so repeated planning passes report each problem once. */
  private final Set<Element> reported = new HashSet<>();

  /**
   * Assigns each binding of every split module to a side, validates the result and records the
   * scenario provision methods.
   */
  private List<SplitModule> planSplits(TypeElement componentBuilder) {
    if (splitModules.isEmpty() || failed) return List.of();
    collectExplicitKeys(componentBuilder);
    planPlacement();
    while (!failed && promoteRootModulesNeedingScenario()) {
      planPlacement();
    }
    return failed ? List.of() : finish();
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

  /**
   * Collects every explicitly bound key. Promotion only moves modules between the root, scenario
   * and split sets, so these never change.
   */
  private void collectExplicitKeys(TypeElement componentBuilder) {
    Set<TypeElement> allModules = new LinkedHashSet<>();
    for (TypeElement module : rootListedModules) allModules.addAll(tree(module));
    for (TypeElement module : scenarioModules) allModules.addAll(tree(module));
    for (TypeElement module : splitModules) allModules.addAll(tree(module));
    for (TypeElement module : allModules) {
      for (ExecutableElement method : methods(module)) {
        bindingKey(method, module).ifPresent(explicitKeys::add);
      }
    }
    if (componentBuilder != null) explicitKeys.addAll(bindsInstanceKeys(componentBuilder));
  }

  /** Computes which side each split binding goes on, moving bindings until nothing changes. */
  private void planPlacement() {
    scenarioKeys.clear();
    rootOptionalDeclarations.clear();
    scenarioOptionalDeclarations.clear();
    rootInstalledCollections.clear();
    scenarioCollections.clear();
    rootSide.clear();
    scenarioSide.clear();
    rootSubcomponents.clear();
    scenarioSubcomponents.clear();
    rootSideCollections.clear();
    injectMemo.clear();

    // Modules Dagger installs on the root component; their bindings exist on both sides.
    Set<TypeElement> rootInstalled = new LinkedHashSet<>();
    for (TypeElement module : rootListedModules) rootInstalled.addAll(tree(module));
    for (TypeElement module : realRootIncludes()) rootInstalled.addAll(tree(module));

    Set<TypeElement> scenarioTrees = new LinkedHashSet<>();
    for (TypeElement module : scenarioModules) scenarioTrees.addAll(tree(module));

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
        collectionKey(method, member)
            .ifPresent(key -> scenarioCollections.putIfAbsent(key, method));
        optionalDeclarationKey(method, member)
            .ifPresent(key -> scenarioOptionalDeclarations.putIfAbsent(key, method));
      }
      // A subcomponent a scenario module declares is a child of the per-scenario component, so its
      // creator is only bound there.
      for (TypeElement subcomponent : declaredSubcomponents(member)) {
        for (TypeElement creator : subcomponentCreators(subcomponent)) {
          scenarioKeys.putIfAbsent(key(creator.asType(), creator), subcomponent);
        }
      }
    }

    Set<Site> movable = new LinkedHashSet<>();
    Set<SubcomponentSite> movableSubcomponents = new LinkedHashSet<>();
    for (TypeElement module : allSplitModules()) {
      List<ExecutableElement> root = new ArrayList<>();
      List<ExecutableElement> scenario = new ArrayList<>();
      rootSide.put(module, root);
      scenarioSide.put(module, scenario);
      for (ExecutableElement method : methods(module)) {
        Site site = new Site(module, method);
        if (isScenarioScoped(method)) {
          scenario.add(method);
          bindingKey(method, module).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
          collectionKey(site).ifPresent(key -> scenarioCollections.putIfAbsent(key, method));
        } else {
          root.add(method);
          collectionKey(site).ifPresent(key -> rootSideCollections.merge(key, 1, Integer::sum));
          // Declarations carry no scope and stay on the root side.
          optionalDeclarationKey(method, module).ifPresent(rootOptionalDeclarations::add);
          if (isMovable(method)) movable.add(site);
        }
      }
      rootSubcomponents.put(module, new ArrayList<>(declaredSubcomponents(module)));
      scenarioSubcomponents.put(module, new ArrayList<>());
      for (TypeElement subcomponent : declaredSubcomponents(module)) {
        movableSubcomponents.add(new SubcomponentSite(module, subcomponent));
      }
    }

    // Move unscoped bindings and subcomponents that need something only available per scenario,
    // until nothing more moves.
    boolean moved = true;
    while (moved) {
      moved = false;
      for (Site site : new ArrayList<>(movable)) {
        if (!needsScenario(site)) continue;
        rootSide.get(site.module()).remove(site.method());
        scenarioSide.get(site.module()).add(site.method());
        collectionKey(site)
            .ifPresent(key -> {
              rootSideCollections.merge(key, -1, Integer::sum);
              scenarioCollections.putIfAbsent(key, site.method());
            });
        bindingKey(site.method(), site.module())
            .ifPresent(key -> scenarioKeys.putIfAbsent(key, site.method()));
        movable.remove(site);
        moved = true;
      }
      for (SubcomponentSite site : new ArrayList<>(movableSubcomponents)) {
        if (subcomponentNeedsScenario(site.subcomponent()) == null) continue;
        rootSubcomponents.get(site.module()).remove(site.subcomponent());
        scenarioSubcomponents.get(site.module()).add(site.subcomponent());
        for (TypeElement creator : subcomponentCreators(site.subcomponent())) {
          scenarioKeys.putIfAbsent(key(creator.asType(), creator), site.subcomponent());
        }
        movableSubcomponents.remove(site);
        moved = true;
      }
      // A move only adds per-scenario keys, so positive answers stay valid. Negative ones are
      // dropped once per pass rather than per move: a binding that a stale answer kept on the root
      // in this pass is reconsidered in the next one.
      if (moved) injectMemo.values().removeIf(Optional::isEmpty);
    }
  }

  /** Unscoped and {@code @Reusable} bindings may go to either side; declarations stay on root. */
  private boolean isMovable(ExecutableElement method) {
    return !isScenarioScoped(method) && foreignScope(method) == null && !isDeclaration(method);
  }

  private boolean needsScenario(Site site) {
    return dependencies(site).stream().anyMatch(d -> scenarioProvider(d) != null);
  }

  private List<Dependency> dependencies(Site site) {
    return siteDependencies.computeIfAbsent(site, s -> dependencies(s.method(), s.module()));
  }

  private Optional<String> collectionKey(Site site) {
    return siteCollectionKeys.computeIfAbsent(site, s -> collectionKey(s.method(), s.module()));
  }

  /**
   * Finds root modules below split modules (directly or through other root modules) whose unscoped
   * bindings or subcomponents need the scenario. Dagger would install them on the root, where those
   * cannot be resolved, so they are split too, together with every module on the include path down
   * to them (a real module on that path would still install them on the root). A module that a
   * scenario module also installs cannot be split without duplicate bindings, so that is reported,
   * as is a binding with another scope that needs the scenario, which no layout can satisfy.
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
      String needing = null;
      for (ExecutableElement method : methods(candidate)) {
        if (isMovable(method)) {
          if (needing == null && needsScenario(new Site(candidate, method))) {
            needing = "binding " + method.getSimpleName() + "()";
          }
        } else if (!isDeclaration(method)) {
          reportScenarioDependency(method, candidate);
        }
      }
      for (TypeElement subcomponent : declaredSubcomponents(candidate)) {
        if (needing == null && subcomponentNeedsScenario(subcomponent) != null) {
          needing = "subcomponent " + subcomponent.getSimpleName();
        }
      }
      if (needing == null) continue;
      if (scenarioTrees.contains(candidate)) {
        error(
            "Module "
                + candidate.getQualifiedName()
                + " is included by a module that mixes @ScenarioScope with other scopes, and its "
                + needing
                + " needs a per-scenario binding, but a scenario module also installs it in"
                + " the per-scenario component. It cannot be split without binding its keys"
                + " twice; include it from only one of them.",
            candidate);
        return false;
      }
      for (TypeElement module : belowSplits) {
        if (tree(module).contains(candidate)) changed |= promotedModules.add(module);
      }
    }
    return changed && !failed;
  }

  /** Validates the final placement and builds the split modules. */
  private List<SplitModule> finish() {
    // Generated names flatten nesting (Outer.Inner -> Outer_Inner_...), so two modules can collide.
    Map<String, TypeElement> generatedNames = new HashMap<>();
    Set<TypeElement> allSplitModules = allSplitModules();
    for (TypeElement module : allSplitModules) {
      validateDeclarations(module, allSplitModules);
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
      boolean rootInstance = SplitModule.hasInstanceMethod(rootSide.get(module));
      boolean scenarioInstance = SplitModule.hasInstanceMethod(scenarioSide.get(module));
      ExecutableElement constructor = null;
      if (rootInstance || scenarioInstance) {
        constructor = instanceConstructor(module);
        // The scenario-side instance is created per scenario, so only the root one is limited.
        if (constructor != null && rootInstance) reportScenarioDependency(constructor, module);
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
              typeMirrors(rootSubcomponents.get(module)),
              typeMirrors(scenarioSubcomponents.get(module)),
              listedSplitModules.contains(module),
              splitModules.contains(module),
              rootIncludes,
              scenarioIncludes,
              splitIncludes));
    }
    return result;
  }

  private static List<TypeMirror> typeMirrors(List<TypeElement> elements) {
    return elements.stream().map(TypeElement::asType).toList();
  }

  /**
   * Returns the keys a component or subcomponent creator binds with {@code @BindsInstance}. Dagger
   * accepts the annotation on the method or on the parameter, and keys the value by the parameter
   * only: a qualifier on the method is ignored. Parameter types are resolved as members of the
   * creator, so a setter inherited from a generic interface gets its concrete type.
   */
  private Set<String> bindsInstanceKeys(TypeElement creator) {
    Set<String> keys = new LinkedHashSet<>();
    for (Element member : elements.getAllMembers(creator)) {
      if (member.getKind() != ElementKind.METHOD) continue;
      ExecutableElement method = (ExecutableElement) member;
      boolean onMethod =
          ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerBindsInstance);
      for (int i = 0; i < method.getParameters().size(); i++) {
        VariableElement parameter = method.getParameters().get(i);
        if (onMethod
            || ctx.annotationUtils.hasAnnotation(parameter, ctx.knownTypes.daggerBindsInstance)) {
          keys.add(key(memberType(types, method, creator).getParameterTypes().get(i), parameter));
        }
      }
    }
    return keys;
  }

  /**
   * Reports an error if a root-side binding (or the constructor of a split module) depends on a key
   * that only exists per scenario.
   */
  private void reportScenarioDependency(ExecutableElement element, TypeElement module) {
    for (Dependency dependency : dependencies(element, module)) {
      Element provider = scenarioProvider(dependency);
      if (provider == null) continue;
      if (!reported.add(element)) return;
      String what =
          element.getKind() == ElementKind.CONSTRUCTOR
              ? "The constructor of " + module.getQualifiedName()
              : "Binding " + module.getSimpleName() + "." + element.getSimpleName() + "()";
      error(
          what
              + " is installed on the root component but depends on "
              + TypeName.get(dependency.type())
              + ", which is only bound per scenario (by "
              + describe(provider)
              + "). Make it @ScenarioScope, or remove the dependency.",
          element);
      return;
    }
  }

  /** Describes the binding that makes a key per-scenario, for error messages. */
  private String describe(Element provider) {
    if (provider instanceof ExecutableElement method) {
      return ((TypeElement) method.getEnclosingElement()).getSimpleName()
          + "."
          + method.getSimpleName()
          + "()";
    }
    TypeElement type = (TypeElement) provider;
    if (ctx.annotationUtils.hasAnnotation(type, ctx.knownTypes.daggerSubcomponent)) {
      return "the subcomponent " + type.getQualifiedName() + ", which needs per-scenario bindings";
    }
    return "the @ScenarioScope class " + type.getQualifiedName();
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
      if (explicitKeys.contains(dependency.key())
          || rootOptionalDeclarations.contains(dependency.optionalKey())) {
        return null;
      }
      return scenarioOptionalDeclarations.get(dependency.optionalKey());
    }
    if (dependency.collectionKey() != null
        && !explicitKeys.contains(dependency.key())
        && !collectionOnRoot(dependency.collectionKey())) {
      Element contributor = scenarioCollections.get(dependency.collectionKey());
      if (contributor != null) return contributor;
    }
    if (explicitKeys.contains(dependency.key()) || dependency.qualified()) return null;
    return injectedTypeNeedsScenario(dependency).orElse(null);
  }

  private boolean collectionOnRoot(String collectionKey) {
    return rootInstalledCollections.contains(collectionKey)
        || rootSideCollections.getOrDefault(collectionKey, 0) > 0;
  }

  /**
   * For a dependency with no explicit binding, follows what Dagger builds for it in the requesting
   * component: an unscoped {@code @Inject} class (its constructor and members), an
   * {@code @AssistedFactory} (the non-assisted dependencies of the type it creates), or a {@code
   * MembersInjector<T>} (the members of {@code T}). It needs the per-scenario component when one of
   * those dependencies does.
   *
   * <p>Each top-level walk visits a key at most once, cutting cycles (which Dagger allows through
   * {@code Provider} and {@code Lazy}), so it is linear in the number of types reached. If the walk
   * finds nothing, nothing it visited can reach a per-scenario binding, so every visited key is
   * memoised as not needing the scenario. A positive answer is memoised along the path that found
   * it; other negative answers in such a walk may have been cut short and are not memoised.
   */
  private Optional<Element> injectedTypeNeedsScenario(Dependency dependency) {
    String key = dependency.key();
    Optional<Element> memoised = injectMemo.get(key);
    if (memoised != null) return memoised;
    // The walk set is cleared when the outermost call returns, so it is empty only outside a walk.
    boolean outermost = injectWalk.isEmpty();
    if (!injectWalk.add(key)) return Optional.empty();
    Optional<Element> result = constructedTypeNeedsScenario(dependency.type());
    if (result.isPresent()) {
      injectMemo.put(key, result);
    } else if (outermost) {
      injectWalk.forEach(visited -> injectMemo.put(visited, Optional.empty()));
    }
    if (outermost) injectWalk.clear();
    return result;
  }

  private Optional<Element> constructedTypeNeedsScenario(TypeMirror type) {
    if (!(type instanceof DeclaredType declared)
        || !(declared.asElement() instanceof TypeElement element)) {
      return Optional.empty();
    }
    List<Dependency> dependencies;
    if (rawName(declared).equals("dagger.MembersInjector")
        && declared.getTypeArguments().size() == 1
        && declared.getTypeArguments().getFirst() instanceof DeclaredType target) {
      dependencies = memberDependencies(target);
    } else if (ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.daggerAssistedFactory)) {
      dependencies = assistedDependencies(declared);
    } else {
      ExecutableElement constructor = injectConstructor(element);
      if (constructor == null) return Optional.empty();
      if (ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.scenarioScope)) {
        return Optional.of(element);
      }
      if (foreignScope(element) != null) return Optional.empty();
      dependencies = new ArrayList<>(dependencies(constructor, declared));
      dependencies.addAll(memberDependencies(declared));
    }
    for (Dependency inner : dependencies) {
      Element provider = scenarioProvider(inner);
      if (provider != null) return Optional.of(provider);
    }
    return Optional.empty();
  }

  private ExecutableElement injectConstructor(TypeElement type) {
    return annotatedConstructor(type, this::isInjectAnnotated);
  }

  private ExecutableElement annotatedConstructor(
      TypeElement type, java.util.function.Predicate<Element> annotated) {
    for (Element enclosed : type.getEnclosedElements()) {
      if (enclosed.getKind() == ElementKind.CONSTRUCTOR && annotated.test(enclosed)) {
        return (ExecutableElement) enclosed;
      }
    }
    return null;
  }

  /**
   * Dependencies of the type an {@code @AssistedFactory} creates: the parameters of its
   * {@code @AssistedInject} constructor that are not {@code @Assisted}, and its injected members.
   */
  private List<Dependency> assistedDependencies(DeclaredType factory) {
    for (Element member : elements.getAllMembers((TypeElement) factory.asElement())) {
      if (member.getKind() != ElementKind.METHOD || !isAbstract((ExecutableElement) member)) {
        continue;
      }
      TypeMirror created = ((ExecutableType) types.asMemberOf(factory, member)).getReturnType();
      if (!(created instanceof DeclaredType createdType)
          || !(createdType.asElement() instanceof TypeElement createdElement)) {
        return List.of();
      }
      ExecutableElement constructor =
          annotatedConstructor(
              createdElement,
              e -> ctx.annotationUtils.hasAnnotation(e, ctx.knownTypes.daggerAssistedInject));
      if (constructor == null) return List.of();
      List<Dependency> result = new ArrayList<>();
      List<? extends TypeMirror> parameterTypes =
          ((ExecutableType) types.asMemberOf(createdType, constructor)).getParameterTypes();
      for (int i = 0; i < parameterTypes.size(); i++) {
        VariableElement parameter = constructor.getParameters().get(i);
        if (ctx.annotationUtils.hasAnnotation(parameter, ctx.knownTypes.daggerAssisted)) continue;
        result.add(dependency(parameterTypes.get(i), parameter));
      }
      result.addAll(memberDependencies(createdType));
      return result;
    }
    return List.of();
  }

  /**
   * Dependencies of the injected fields and methods of a class and every superclass. Dagger injects
   * superclass members through the superclass's own members injector, so package-private members in
   * another package count too; a method overridden further down the hierarchy is skipped.
   */
  private List<Dependency> memberDependencies(DeclaredType declared) {
    List<Dependency> result = new ArrayList<>();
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
      if (isUnresolved(((TypeElement) current.asElement()).getSuperclass())) {
        sawUnresolved(current.asElement());
      }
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

  // ---------------------------------------------------------------------------------------------
  // Subcomponents
  // ---------------------------------------------------------------------------------------------

  /**
   * Returns the binding that makes a subcomponent need the per-scenario component, or {@code null}.
   * A subcomponent resolves what its own modules and creator do not bind from its parent, so it
   * needs the scenario when one of its entry points, injected members or module bindings depends on
   * a key that is only bound per scenario.
   */
  private Element subcomponentNeedsScenario(TypeElement subcomponent) {
    SubcomponentGraph graph =
        subcomponentGraphs.computeIfAbsent(subcomponent, this::subcomponentGraph);
    for (Dependency dependency : graph.dependencies()) {
      if (graph.ownKeys().contains(dependency.key())
          || (dependency.collectionKey() != null
              && graph.ownKeys().contains(dependency.collectionKey()))) {
        continue;
      }
      Element provider = scenarioProvider(dependency);
      if (provider != null) return provider;
    }
    return null;
  }

  /**
   * What a subcomponent binds itself (from its modules and creator) and what its entry points,
   * injected members and module bindings depend on.
   */
  private record SubcomponentGraph(Set<String> ownKeys, List<Dependency> dependencies) {}

  private final Map<TypeElement, SubcomponentGraph> subcomponentGraphs = new HashMap<>();

  private SubcomponentGraph subcomponentGraph(TypeElement subcomponent) {
    Set<String> ownKeys = new HashSet<>();
    List<Dependency> dependencies = new ArrayList<>();
    Set<TypeElement> modules = new LinkedHashSet<>();
    if (hasUnresolvedClassLiteral(subcomponent, ctx.knownTypes.daggerSubcomponent, "modules")) {
      sawUnresolved(subcomponent);
    }
    for (TypeMirror module :
        ctx.annotationUtils.getClassArrayValue(
            subcomponent, ctx.knownTypes.daggerSubcomponent, "modules")) {
      if (types.asElement(module) instanceof TypeElement moduleElement) {
        modules.addAll(tree(moduleElement));
      }
    }
    for (TypeElement module : modules) {
      Element unresolved = unresolvedTypeIn(module);
      if (unresolved != null) sawUnresolved(unresolved);
      for (ExecutableElement method : methods(module)) {
        bindingKey(method, module).ifPresent(ownKeys::add);
        collectionKey(method, module).ifPresent(ownKeys::add);
        dependencies.addAll(dependencies(method, module));
      }
    }
    for (TypeElement creator : subcomponentCreators(subcomponent)) {
      Element unresolved = unresolvedMethodIn(creator);
      if (unresolved != null) sawUnresolved(unresolved);
      ownKeys.addAll(bindsInstanceKeys(creator));
    }
    DeclaredType subcomponentType = (DeclaredType) subcomponent.asType();
    for (Element member : elements.getAllMembers(subcomponent)) {
      if (member.getKind() != ElementKind.METHOD) continue;
      ExecutableElement method = (ExecutableElement) member;
      if (!isAbstract(method)) continue;
      ExecutableType methodType = (ExecutableType) types.asMemberOf(subcomponentType, method);
      if (method.getParameters().isEmpty()) {
        if (methodType.getReturnType().getKind() == TypeKind.VOID) continue;
        Element returned = types.asElement(methodType.getReturnType());
        // A nested subcomponent or its creator is resolved by the nested subcomponent itself.
        if (returned != null && isSubcomponentOrCreator(returned)) continue;
        dependencies.add(dependency(methodType.getReturnType(), method));
      } else if (method.getParameters().size() == 1
          && methodType.getParameterTypes().getFirst() instanceof DeclaredType injected) {
        dependencies.addAll(memberDependencies(injected));
      }
    }
    return new SubcomponentGraph(ownKeys, dependencies);
  }

  private boolean isSubcomponentOrCreator(Element element) {
    return ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.daggerSubcomponent)
        || ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.daggerSubcomponentBuilder)
        || ctx.annotationUtils.hasAnnotation(element, ctx.knownTypes.daggerSubcomponentFactory);
  }

  /** Returns the subcomponent's {@code @Subcomponent.Builder} or {@code .Factory} types. */
  private List<TypeElement> subcomponentCreators(TypeElement subcomponent) {
    List<TypeElement> creators = new ArrayList<>();
    for (Element enclosed : subcomponent.getEnclosedElements()) {
      if (enclosed instanceof TypeElement type
          && (ctx.annotationUtils.hasAnnotation(type, ctx.knownTypes.daggerSubcomponentBuilder)
              || ctx.annotationUtils.hasAnnotation(
                  type, ctx.knownTypes.daggerSubcomponentFactory))) {
        creators.add(type);
      }
    }
    return creators;
  }

  // ---------------------------------------------------------------------------------------------
  // Validation
  // ---------------------------------------------------------------------------------------------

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
   * Returns the constructor used to create a split module that has instance {@code Provides}
   * methods: its only non-private constructor, else its non-private no-argument constructor (the
   * one Dagger itself would use). Otherwise reports an error and returns {@code null}.
   */
  private ExecutableElement instanceConstructor(TypeElement module) {
    List<ExecutableElement> constructors = new ArrayList<>();
    for (Element enclosed : module.getEnclosedElements()) {
      if (enclosed.getKind() == ElementKind.CONSTRUCTOR
          && !enclosed.getModifiers().contains(Modifier.PRIVATE)) {
        constructors.add((ExecutableElement) enclosed);
      }
    }
    if (!module.getModifiers().contains(Modifier.ABSTRACT)) {
      if (constructors.size() == 1) return constructors.getFirst();
      for (ExecutableElement constructor : constructors) {
        if (constructor.getParameters().isEmpty()) return constructor;
      }
    }
    String reason =
        splitModules.contains(module)
            ? "mixes @ScenarioScope with other scopes"
            : "is split because it is included by a module that mixes scopes, and its module tree"
                + " has bindings that need the scenario,";
    error(
        "Module "
            + module.getQualifiedName()
            + " "
            + reason
            + " and has instance @Provides methods, so cucumber-dagger creates it itself: once for"
            + " the root component, and once per scenario for its per-scenario bindings. It must be"
            + " a non-abstract class with exactly one non-private constructor, or a non-private"
            + " no-argument constructor; constructor parameters are injected.",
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
    return Optional.of(key(memberType(types, method, module).getReturnType(), method));
  }

  /**
   * Returns the collection key a multibinding method makes available: {@code Set<T>} for {@code
   * IntoSet} and {@code @ElementsIntoSet}, {@code Map<K, V>} for {@code @IntoMap}, and the declared
   * type for {@code @Multibinds}.
   */
  private Optional<String> collectionKey(ExecutableElement method, TypeElement module) {
    TypeMirror returnType = boxed(memberType(types, method, module).getReturnType());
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
    TypeMirror valueType = boxed(memberType(types, method, module).getReturnType());
    return Optional.of(key(types.getDeclaredType(optional, valueType), method));
  }

  /** Returns the map key type declared by the method's {@code @MapKey} annotation. */
  private TypeMirror mapKeyType(ExecutableElement method) {
    for (AnnotationMirror mirror : method.getAnnotationMirrors()) {
      TypeElement annotationType = annotationType(mirror);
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
    if (isUnresolved(type)) sawUnresolved(annotated);
    TypeMirror boxedType = boxed(unwrapFramework(type));
    String collectionKey = isCollection(boxedType) ? key(normalised(boxedType), annotated) : null;
    String optionalKey = null;
    if (boxedType instanceof DeclaredType optional
        && OPTIONAL_TYPES.contains(rawName(optional))
        && optional.getTypeArguments().size() == 1) {
      // @BindsOptionalOf satisfies both java.util.Optional and Guava's Optional; declarations are
      // keyed by the java.util form.
      TypeMirror value = boxed(unwrapFramework(optional.getTypeArguments().getFirst()));
      TypeElement optionalElement = elements.getTypeElement("java.util.Optional");
      optionalKey = key(types.getDeclaredType(optionalElement, value), annotated);
    }
    return new Dependency(
        key(boxedType, annotated),
        collectionKey,
        optionalKey,
        boxedType,
        isQualified(ctx, annotated));
  }

  private static final Set<String> OPTIONAL_TYPES =
      Set.of("java.util.Optional", "com.google.common.base.Optional");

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
    return "@" + annotationType(mirror).getQualifiedName() + "(" + values + ")";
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

  /**
   * Returns {@code executable} as a member of {@code container}, so a method inherited from a
   * generic supertype gets concrete parameter and return types.
   */
  static ExecutableType memberType(
      Types types, ExecutableElement executable, TypeElement container) {
    return (ExecutableType) types.asMemberOf((DeclaredType) container.asType(), executable);
  }

  // ---------------------------------------------------------------------------------------------
  // Binding method predicates
  // ---------------------------------------------------------------------------------------------

  private boolean isScenarioScoped(ExecutableElement method) {
    return ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.scenarioScope);
  }

  /** Returns the element's scope if it is neither {@code @ScenarioScope} nor {@code @Reusable}. */
  private AnnotationMirror foreignScope(Element element) {
    for (AnnotationMirror scope :
        ctx.annotationUtils.findMetaAnnotatedWithAny(
            element.getAnnotationMirrors(),
            ctx.knownTypes.jakartaScope,
            ctx.knownTypes.javaxScope)) {
      TypeElement scopeType = annotationType(scope);
      if (scopeType.equals(ctx.knownTypes.scenarioScope)
          || scopeType.equals(ctx.knownTypes.daggerReusable)) continue;
      return scope;
    }
    return null;
  }

  private static TypeElement annotationType(AnnotationMirror mirror) {
    return (TypeElement) mirror.getAnnotationType().asElement();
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
    TypeMirror returnType = memberType(types, method, module).getReturnType();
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
    return treeMemo.computeIfAbsent(
        module,
        m -> {
          Set<TypeElement> tree = moduleTree(ctx, m);
          tree.removeIf(this::isOwnModule);
          return tree;
        });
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
