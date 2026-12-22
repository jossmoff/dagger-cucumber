package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.AnnotationSpec;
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
      case ROOT -> {}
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

  /**
   * Assigns each binding of every split module to a side, validates the result and records the
   * scenario provision methods.
   */
  private List<SplitModule> planSplits() {
    // Keys bound only in the per-scenario subcomponent.
    Map<String, ExecutableElement> scenarioKeys = new LinkedHashMap<>();
    for (TypeElement module : scenarioModules) {
      for (TypeElement member : moduleTree(ctx, module)) {
        if (kind(member) == Kind.ROOT) continue; // repeated on the root side too
        for (ExecutableElement method : bindingMethods(ctx, member)) {
          bindingKey(method, member).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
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
          bindingKey(method, module).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
        } else {
          root.add(method);
          if (foreignScope(method) == null && !isDeclaration(method)) movable.put(method, module);
        }
      }
      rootSide.put(module, root);
      scenarioSide.put(module, scenario);
    }

    // Move unscoped bindings that need a scenario-only key, until nothing more moves.
    boolean moved = true;
    while (moved) {
      moved = false;
      for (Map.Entry<ExecutableElement, TypeElement> entry : new ArrayList<>(movable.entrySet())) {
        ExecutableElement method = entry.getKey();
        TypeElement module = entry.getValue();
        if (dependencyKeys(method, module).stream().noneMatch(scenarioKeys::containsKey)) continue;
        rootSide.get(module).remove(method);
        scenarioSide.get(module).add(method);
        bindingKey(method, module).ifPresent(key -> scenarioKeys.putIfAbsent(key, method));
        movable.remove(method);
        moved = true;
      }
    }

    List<SplitModule> result = new ArrayList<>();
    for (TypeElement module : splitModules) {
      for (ExecutableElement method : rootSide.get(module)) {
        reportScenarioDependency(method, module, dependencyKeys(method, module), scenarioKeys);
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
        if (constructor != null) {
          reportScenarioDependency(
              constructor, module, parameterKeys(constructor, module), scenarioKeys);
        }
      }
      result.add(
          new SplitModule(
              module,
              List.copyOf(rootSide.get(module)),
              List.copyOf(scenarioSide.get(module)),
              constructor));
    }
    return result;
  }

  /** Reports an error if a root-side binding depends on a key that only exists per scenario. */
  private void reportScenarioDependency(
      ExecutableElement element,
      TypeElement module,
      Set<String> dependencies,
      Map<String, ExecutableElement> scenarioKeys) {
    for (String dependency : dependencies) {
      ExecutableElement provider = scenarioKeys.get(dependency);
      if (provider == null) continue;
      String what =
          element.getKind() == ElementKind.CONSTRUCTOR
              ? "The constructor of " + module.getQualifiedName()
              : "Binding " + module.getSimpleName() + "." + element.getSimpleName() + "()";
      error(
          what
              + " is installed on the root component but depends on "
              + dependency.trim()
              + ", which is only bound per scenario (by "
              + ((TypeElement) provider.getEnclosingElement()).getSimpleName()
              + "."
              + provider.getSimpleName()
              + "()). Make it @ScenarioScope, or remove the dependency.",
          element);
      return;
    }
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
   * Returns the key a binding method provides, or empty for multibinding contributions and
   * declarations, which do not bind a unique key.
   */
  private Optional<String> bindingKey(ExecutableElement method, TypeElement module) {
    if (isMultibindingContribution(method) || isDeclaration(method)) {
      return Optional.empty();
    }
    return Optional.of(key(memberType(method, module).getReturnType(), method));
  }

  /** Returns the keys a binding method depends on, unwrapping {@code Provider}/{@code Lazy}. */
  private Set<String> dependencyKeys(ExecutableElement method, TypeElement module) {
    return parameterKeys(method, module);
  }

  /** Returns the keys of an executable's parameters, unwrapping framework types. */
  private Set<String> parameterKeys(ExecutableElement executable, TypeElement module) {
    Set<String> keys = new LinkedHashSet<>();
    List<? extends TypeMirror> parameterTypes = memberType(executable, module).getParameterTypes();
    List<? extends VariableElement> parameters = executable.getParameters();
    for (int i = 0; i < parameters.size(); i++) {
      keys.add(key(unwrapFramework(parameterTypes.get(i)), parameters.get(i)));
    }
    return keys;
  }

  private String key(TypeMirror type, Element annotated) {
    TypeMirror boxed =
        type.getKind().isPrimitive()
            ? types.boxedClass(types.getPrimitiveType(type.getKind())).asType()
            : type;
    String qualifiers =
        qualifiers(ctx, annotated).stream()
            .map(mirror -> AnnotationSpec.get(mirror).toString())
            .sorted()
            .collect(Collectors.joining(" "));
    return (qualifiers + " " + TypeName.get(boxed)).trim();
  }

  private static final Set<String> FRAMEWORK_TYPES =
      Set.of(
          "jakarta.inject.Provider", "javax.inject.Provider", "dagger.Lazy", "java.util.Optional");

  private TypeMirror unwrapFramework(TypeMirror type) {
    while (type instanceof DeclaredType declared
        && declared.getTypeArguments().size() == 1
        && FRAMEWORK_TYPES.contains(
            ((TypeElement) declared.asElement()).getQualifiedName().toString())) {
      type = declared.getTypeArguments().getFirst();
    }
    return type;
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
  private TypeElement foreignScope(ExecutableElement method) {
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
