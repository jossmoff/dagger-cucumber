package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.TypeName;
import java.util.ArrayList;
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
 * depend, directly or transitively, on a binding that only exists per scenario.
 */
final class ModuleLayout {

  /** Result of {@link #build}. */
  record Result(
      List<TypeElement> scenarioModules,
      List<TypeElement> additionalRootModules,
      List<SplitModule> splitModules,
      Map<TypeName, String> scopedProvisionMethods,
      boolean failed) {}

  private enum Kind {
    ROOT,
    SCENARIO,
    SPLIT
  }

  private final ProcessingContext ctx;
  private final Types types;
  private final Elements elements;
  private final Map<TypeElement, Kind> kinds = new LinkedHashMap<>();
  private final Set<TypeElement> scenarioModules = new LinkedHashSet<>();
  private final Set<TypeElement> additionalRootModules = new LinkedHashSet<>();
  private final Set<TypeElement> splitModules = new LinkedHashSet<>();
  private final Set<TypeElement> rootListedModules = new LinkedHashSet<>();
  private final Map<TypeName, String> scopedProvisionMethods = new LinkedHashMap<>();
  private boolean failed = false;

  private ModuleLayout(ProcessingContext ctx) {
    this.ctx = ctx;
    this.types = ctx.processingEnv.getTypeUtils();
    this.elements = ctx.processingEnv.getElementUtils();
  }

  /** Lays out the modules listed on the root component. */
  static Result build(ProcessingContext ctx, List<TypeMirror> listedModules) {
    ModuleLayout layout = new ModuleLayout(ctx);
    for (TypeMirror listed : listedModules) {
      if (ctx.processingEnv.getTypeUtils().asElement(listed) instanceof TypeElement module) {
        layout.place(module);
      }
    }
    List<SplitModule> splits = layout.planSplits();
    return new Result(
        List.copyOf(layout.scenarioModules),
        List.copyOf(layout.additionalRootModules),
        splits,
        layout.scopedProvisionMethods,
        layout.failed);
  }

  // ---------------------------------------------------------------------------------------------
  // Classification
  // ---------------------------------------------------------------------------------------------

  /** Places a module reached from the root, or from the {@code includes} of a split module. */
  private void place(TypeElement module) {
    switch (kind(module)) {
      case ROOT -> rootListedModules.add(module);
      case SCENARIO -> {
        if (scenarioModules.add(module)) {
          for (TypeElement member : moduleTree(ctx, module)) {
            for (ExecutableElement method : bindingMethods(ctx, member)) {
              if (isScenarioScoped(method)) addScopedProvisionMethod(method, member);
            }
          }
        }
      }
      case SPLIT -> {
        if (splitModules.add(module)) {
          for (TypeElement included : directIncludes(module)) {
            if (kind(included) == Kind.ROOT) {
              additionalRootModules.add(included);
            } else {
              place(included);
            }
          }
        }
      }
    }
  }

  private Kind kind(TypeElement module) {
    Kind cached = kinds.get(module);
    if (cached != null) return cached;
    boolean scenario = false;
    boolean foreign = false;
    for (TypeElement member : moduleTree(ctx, module)) {
      for (ExecutableElement method : bindingMethods(ctx, member)) {
        scenario |= isScenarioScoped(method);
        foreign |= foreignScope(method) != null;
      }
    }
    Kind kind = !scenario ? Kind.ROOT : foreign ? Kind.SPLIT : Kind.SCENARIO;
    kinds.put(module, kind);
    return kind;
  }

  private List<TypeElement> directIncludes(TypeElement module) {
    List<TypeElement> includes = new ArrayList<>();
    for (TypeElement type : typeHierarchy(ctx, module)) {
      for (TypeMirror included :
          ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, "includes")) {
        if (types.asElement(included) instanceof TypeElement includedElement) {
          includes.add(includedElement);
        }
      }
    }
    return includes;
  }

  // ---------------------------------------------------------------------------------------------
  // Split planning
  // ---------------------------------------------------------------------------------------------

  /** A dependency of a binding: its key, its (unwrapped) type and whether it is qualified. */
  private record Dependency(String key, TypeMirror type, boolean qualified) {}

  /** Keys bound explicitly by any module method, on either side. */
  private final Map<String, ExecutableElement> explicitKeys = new LinkedHashMap<>();

  /** Keys bound uniquely and only in the per-scenario subcomponent, mapped to their binding. */
  private final Map<String, Element> scenarioKeys = new LinkedHashMap<>();

  /** Multibinding keys ({@code Set<T>}, {@code Map<K, V>}) with per-scenario contributions. */
  private final Set<String> scenarioAggregateKeys = new LinkedHashSet<>();

  /** Memo for {@link #injectedTypeNeedsScenario}, keyed by dependency key and mode. */
  private final Map<String, Optional<Element>> injectMemo = new LinkedHashMap<>();

  /**
   * Assigns each binding of every split module to a side, validates the result and records the
   * scenario provision methods.
   */
  private List<SplitModule> planSplits() {
    if (splitModules.isEmpty()) return List.of();

    // Modules Dagger installs on the root component; their bindings exist on both sides.
    Set<TypeElement> rootInstalled = new LinkedHashSet<>();
    for (TypeElement module : rootListedModules) rootInstalled.addAll(moduleTree(ctx, module));
    for (TypeElement module : additionalRootModules) rootInstalled.addAll(moduleTree(ctx, module));

    Set<TypeElement> allModules = new LinkedHashSet<>(rootInstalled);
    for (TypeElement module : scenarioModules) allModules.addAll(moduleTree(ctx, module));
    allModules.addAll(splitModules);
    for (TypeElement module : allModules) {
      for (ExecutableElement method : bindingMethods(ctx, module)) {
        bindingKey(method, module).ifPresent(key -> explicitKeys.putIfAbsent(key, method));
      }
    }

    for (TypeElement scenarioModule : scenarioModules) {
      for (TypeElement member : moduleTree(ctx, scenarioModule)) {
        if (rootInstalled.contains(member)) continue;
        for (ExecutableElement method : bindingMethods(ctx, member)) {
          recordScenarioBinding(method, member);
        }
      }
    }

    Map<TypeElement, List<ExecutableElement>> rootSide = new LinkedHashMap<>();
    Map<TypeElement, List<ExecutableElement>> scenarioSide = new LinkedHashMap<>();
    Map<ExecutableElement, TypeElement> movable = new LinkedHashMap<>();
    for (TypeElement module : splitModules) {
      List<ExecutableElement> root = new ArrayList<>();
      List<ExecutableElement> scenario = new ArrayList<>();
      for (ExecutableElement method : bindingMethods(ctx, module)) {
        if (isScenarioScoped(method)) {
          scenario.add(method);
          recordScenarioBinding(method, module);
        } else {
          root.add(method);
          if (foreignScope(method) == null && !isDeclaration(method)) movable.put(method, module);
        }
      }
      rootSide.put(module, root);
      scenarioSide.put(module, scenario);
    }

    // Move unscoped bindings that need a scenario-only key (directly, through a multibinding with
    // per-scenario contributions, or through an @Inject class), until nothing more moves.
    boolean moved = true;
    while (moved) {
      moved = false;
      for (Map.Entry<ExecutableElement, TypeElement> entry : new ArrayList<>(movable.entrySet())) {
        ExecutableElement method = entry.getKey();
        TypeElement module = entry.getValue();
        boolean needsScenario =
            dependencies(method, module).stream()
                .anyMatch(d -> scenarioProvider(d, /* forPlacement= */ true) != null);
        if (!needsScenario) continue;
        rootSide.get(module).remove(method);
        scenarioSide.get(module).add(method);
        recordScenarioBinding(method, module);
        injectMemo.clear(); // new scenario keys can change earlier answers
        movable.remove(method);
        moved = true;
      }
    }

    List<SplitModule> result = new ArrayList<>();
    for (TypeElement module : splitModules) {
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
          bindingMethods(ctx, module).stream()
              .anyMatch(m -> !m.getModifiers().contains(Modifier.STATIC) && !isAbstract(m));
      if (needsInstance) {
        constructor = instanceConstructor(module);
        if (constructor != null) reportScenarioDependency(constructor, module);
      }
      result.add(
          new SplitModule(
              module,
              List.copyOf(rootSide.get(module)),
              List.copyOf(scenarioSide.get(module)),
              constructor,
              declaredSubcomponents(module)));
    }
    return result;
  }

  /** Records a binding installed only per scenario: its unique key or its multibinding key. */
  private void recordScenarioBinding(ExecutableElement method, TypeElement module) {
    bindingKey(method, module).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
    aggregateKey(method, module).ifPresent(scenarioAggregateKeys::add);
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
      Element provider = scenarioProvider(dependency, /* forPlacement= */ false);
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
   * Returns the binding that makes {@code dependency} exist only per scenario, or {@code null} if
   * it is also available on the root component.
   *
   * @param forPlacement {@code true} when deciding where an unscoped binding goes. A multibinding
   *     with per-scenario contributions then counts as per-scenario, so the consumer sees the whole
   *     collection. It is not an error for a root binding to consume the root-side collection.
   */
  private Element scenarioProvider(Dependency dependency, boolean forPlacement) {
    Element provider = scenarioKeys.get(dependency.key());
    if (provider != null) return provider;
    if (forPlacement && scenarioAggregateKeys.contains(dependency.key())) {
      return types.asElement(dependency.type());
    }
    if (explicitKeys.containsKey(dependency.key()) || dependency.qualified()) return null;
    return injectedTypeNeedsScenario(dependency, forPlacement).orElse(null);
  }

  /**
   * For a dependency with no explicit binding, follows the type's {@code @Inject} constructor and
   * members, as Dagger does: an unscoped {@code @Inject} class is built in the component that
   * requests it, so it needs the per-scenario component when one of its own dependencies does.
   */
  private Optional<Element> injectedTypeNeedsScenario(Dependency dependency, boolean forPlacement) {
    String memoKey = dependency.key() + "|" + forPlacement;
    if (injectMemo.containsKey(memoKey)) return injectMemo.get(memoKey);
    injectMemo.put(memoKey, Optional.empty()); // breaks cycles
    Optional<Element> result = Optional.empty();
    if (dependency.type() instanceof DeclaredType declared
        && declared.asElement() instanceof TypeElement type) {
      ExecutableElement constructor = injectConstructor(type);
      if (constructor != null) {
        if (ctx.annotationUtils.hasAnnotation(type, ctx.knownTypes.scenarioScope)) {
          result = Optional.of(type);
        } else if (foreignScope(type) == null) {
          for (Dependency inner : injectionDependencies(type, declared, constructor)) {
            Element provider = scenarioProvider(inner, forPlacement);
            if (provider != null) {
              result = Optional.of(provider);
              break;
            }
          }
        }
      }
    }
    injectMemo.put(memoKey, result);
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

  /** Dependencies of an {@code @Inject} class: constructor parameters and injected members. */
  private List<Dependency> injectionDependencies(
      TypeElement type, DeclaredType declared, ExecutableElement constructor) {
    List<Dependency> result = new ArrayList<>(dependencies(constructor, declared));
    for (Element member : elements.getAllMembers(type)) {
      if (member.getModifiers().contains(Modifier.STATIC) || !isInjectAnnotated(member)) continue;
      if (member.getKind() == ElementKind.FIELD) {
        result.add(dependency(types.asMemberOf(declared, member), member));
      } else if (member.getKind() == ElementKind.METHOD) {
        result.addAll(dependencies((ExecutableElement) member, declared));
      }
    }
    return result;
  }

  private boolean isInjectAnnotated(Element element) {
    for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
      String name =
          ((TypeElement) mirror.getAnnotationType().asElement()).getQualifiedName().toString();
      if (name.equals("jakarta.inject.Inject") || name.equals("javax.inject.Inject")) return true;
    }
    return false;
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
    error(
        "Module "
            + module.getQualifiedName()
            + " mixes @ScenarioScope with other scopes and has instance @Provides methods, so"
            + " cucumber-dagger creates it once and shares it between the root and per-scenario"
            + " components. It must be a non-abstract class with exactly one non-private"
            + " constructor, whose parameters are injected from the root component.",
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
   * Returns the collection key a multibinding contribution adds to: {@code Set<T>} for
   * {@code @IntoSet} and {@code @ElementsIntoSet}, {@code Map<K, V>} for {@code @IntoMap}.
   */
  private Optional<String> aggregateKey(ExecutableElement method, TypeElement module) {
    TypeMirror returnType = boxed(memberType(method, module).getReturnType());
    if (ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.daggerElementsIntoSet)) {
      return Optional.of(key(returnType, method));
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

  /** Returns the map key type declared by the method's {@code @MapKey} annotation. */
  private TypeMirror mapKeyType(ExecutableElement method) {
    for (AnnotationMirror mirror : method.getAnnotationMirrors()) {
      TypeElement annotationType = (TypeElement) mirror.getAnnotationType().asElement();
      for (AnnotationMirror meta : annotationType.getAnnotationMirrors()) {
        TypeElement metaType = (TypeElement) meta.getAnnotationType().asElement();
        if (!metaType.getQualifiedName().contentEquals("dagger.MapKey")) continue;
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
   * Builds the dependency for a requested type, unwrapping {@code Provider} and {@code Lazy}, and
   * {@code Optional} unless an explicit binding provides that {@code Optional} itself.
   */
  private Dependency dependency(TypeMirror type, Element annotated) {
    while (type instanceof DeclaredType declared && declared.getTypeArguments().size() == 1) {
      String raw = ((TypeElement) declared.asElement()).getQualifiedName().toString();
      if (FRAMEWORK_TYPES.contains(raw)
          || (raw.equals("java.util.Optional")
              && !explicitKeys.containsKey(key(type, annotated)))) {
        type = declared.getTypeArguments().getFirst();
      } else {
        break;
      }
    }
    return new Dependency(key(type, annotated), boxed(type), isQualified(ctx, annotated));
  }

  private static final Set<String> FRAMEWORK_TYPES =
      Set.of("jakarta.inject.Provider", "javax.inject.Provider", "dagger.Lazy");

  /**
   * Returns a canonical key: the qualifiers, each rendered from its type and all its values
   * (defaults included, in member order), followed by the boxed type. {@code Map<K, Provider<V>>}
   * is normalised to {@code Map<K, V>}, as both request the same multibinding.
   */
  private String key(TypeMirror type, Element annotated) {
    String qualifiers =
        qualifiers(ctx, annotated).stream()
            .map(this::canonical)
            .sorted()
            .collect(Collectors.joining(" "));
    return (qualifiers + " " + TypeName.get(normalised(boxed(type)))).trim();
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

  private TypeMirror normalised(TypeMirror type) {
    if (type instanceof DeclaredType declared
        && ((TypeElement) declared.asElement()).getQualifiedName().contentEquals("java.util.Map")
        && declared.getTypeArguments().size() == 2
        && declared.getTypeArguments().get(1) instanceof DeclaredType value
        && value.getTypeArguments().size() == 1
        && FRAMEWORK_TYPES.contains(
            ((TypeElement) value.asElement()).getQualifiedName().toString())) {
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

  /** Returns the method's scope if it is neither {@code @ScenarioScope} nor {@code @Reusable}. */
  private TypeElement foreignScope(Element method) {
    for (AnnotationMirror scope :
        ctx.annotationUtils.findMetaAnnotatedWithAny(
            method.getAnnotationMirrors(),
            ctx.knownTypes.jakartaScope,
            ctx.knownTypes.javaxScope)) {
      TypeElement scopeType = (TypeElement) scope.getAnnotationType().asElement();
      if (scopeType.equals(ctx.knownTypes.scenarioScope)
          || scopeType.equals(ctx.knownTypes.daggerReusable)) continue;
      return scopeType;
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
  // Shared module scanning
  // ---------------------------------------------------------------------------------------------

  /**
   * Returns {@code module} followed by every module it transitively includes. As in Dagger, the
   * {@code includes} of a module's superclasses count as its own; the superclasses themselves are
   * not added to the tree.
   */
  static Set<TypeElement> moduleTree(ProcessingContext ctx, TypeElement module) {
    Set<TypeElement> tree = new LinkedHashSet<>();
    List<TypeElement> pending = new ArrayList<>(List.of(module));
    Set<TypeElement> seen = new HashSet<>();
    while (!pending.isEmpty()) {
      TypeElement current = pending.removeLast();
      if (!seen.add(current)) continue;
      tree.add(current);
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
