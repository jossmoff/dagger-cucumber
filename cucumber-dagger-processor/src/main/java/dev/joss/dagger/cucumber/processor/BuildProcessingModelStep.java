package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.ArrayTypeName;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.TypeName;
import dev.joss.dagger.cucumber.processor.pipeline.ProcessingStep;
import dev.joss.dagger.cucumber.processor.pipeline.StepResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

/**
 * Pipeline step 4 - assembles the final {@link ProcessingModel} from the data collected by earlier
 * steps.
 *
 * <p>Responsibilities:
 *
 * <ul>
 *   <li>Scans each module listed in the root {@code @Component}, together with every module it
 *       transitively includes (including through {@code @Module} superclasses), for
 *       {@code @Provides}/{@code @Binds} {@code @ScenarioScope} methods, including accessible ones
 *       inherited from superclasses and interfaces. A listed module whose include tree declares any
 *       such method is installed in the scoped subcomponent instead of the root component.
 *   <li>Builds a scoped provision method for each unqualified {@code @ScenarioScope} binding.
 *       Qualified bindings ({@code @Named} or any {@code jakarta}/{@code javax} {@code @Qualifier})
 *       get no provision method; Dagger injects them into step-definition constructors directly.
 *   <li>Reports a compile error when a scenario-scoped module tree also declares bindings with
 *       another scope (e.g. {@code @Singleton}). A module tree may share modules with the root
 *       component, since such a module then holds only unscoped or {@code @Reusable} bindings,
 *       which Dagger allows to repeat in a subcomponent.
 *   <li>Collects unqualified zero-argument provision methods declared on the root component
 *       interface for use in the generated {@code resolveRoot} dispatch.
 *   <li>Copies scope annotations (e.g. {@code @Singleton}) from the root component to the model.
 * </ul>
 */
final class BuildProcessingModelStep
    implements ProcessingStep<ProcessingContext, CollectedStepDefs, ProcessingModel> {

  @Override
  public StepResult<ProcessingModel> execute(ProcessingContext ctx, CollectedStepDefs input) {
    boolean hasErrors = false;

    Map<TypeName, String> scopedProvisionMethods = new LinkedHashMap<>();
    List<TypeElement> userScopedModules = new ArrayList<>();
    List<TypeMirror> userModules =
        ctx.annotationUtils.getClassArrayValue(
            input.rootComponent(), ctx.knownTypes.daggerComponent, "modules");

    for (TypeMirror moduleMirror : userModules) {
      TypeElement listedModule =
          (TypeElement) ctx.processingEnv.getTypeUtils().asElement(moduleMirror);
      if (listedModule == null) continue;

      Set<TypeElement> tree = moduleTree(ctx, listedModule);
      if (tree.stream().noneMatch(m -> declaresScenarioScopedBinding(ctx, m))) continue;

      userScopedModules.add(listedModule);
      for (TypeElement module : tree) {
        for (ExecutableElement method : bindingMethods(ctx, module)) {
          if (ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.scenarioScope)) {
            addScopedProvisionMethod(ctx, method, module, scopedProvisionMethods);
          } else {
            hasErrors |= reportForeignScope(ctx, method, module, listedModule);
          }
        }
      }
    }

    if (hasErrors) return StepResult.failed();

    // Parameterized bindings (e.g. List<String>) stay injectable through Dagger, but have no class
    // literal for the Class<?>-keyed resolver dispatch, so they get no provision method.
    scopedProvisionMethods.keySet().removeIf(type -> !hasClassLiteral(type));

    // Collect abstract zero-argument provision methods on the root component interface for
    // resolveRoot dispatch in GeneratedComponentResolver. Qualified provision methods are skipped:
    // the Class<?>-keyed dispatch cannot tell them apart from an unqualified binding of that type.
    // Parameterized return types are skipped too, as they have no class literal.
    Map<TypeName, String> rootProvisionMethods = new LinkedHashMap<>();
    for (Element member :
        ctx.processingEnv.getElementUtils().getAllMembers(input.rootComponent())) {
      if (member.getKind() != ElementKind.METHOD) continue;
      ExecutableElement method = (ExecutableElement) member;
      if (!method.getModifiers().contains(Modifier.ABSTRACT)) continue;
      if (!method.getParameters().isEmpty()) continue;
      if (method.getReturnType().getKind() == TypeKind.VOID) continue;
      TypeElement declaringType = (TypeElement) method.getEnclosingElement();
      if (declaringType.getQualifiedName().contentEquals("java.lang.Object")) continue;
      if (isQualified(ctx, method)) continue;
      TypeName returnType = TypeName.get(method.getReturnType());
      if (!hasClassLiteral(returnType)) continue;
      rootProvisionMethods.put(returnType, method.getSimpleName().toString());
    }

    List<AnnotationMirror> scopeAnnotations =
        ctx.annotationUtils.findMetaAnnotatedWithAny(
            input.rootComponent().getAnnotationMirrors(),
            ctx.knownTypes.jakartaScope,
            ctx.knownTypes.javaxScope);

    // Exclude step-def types already covered by a scoped provision method to avoid duplicate
    // provision methods in GeneratedScopedComponent.
    Map<TypeName, String> stepDefMethods = new LinkedHashMap<>(input.stepDefMethods());
    scopedProvisionMethods.keySet().forEach(stepDefMethods::remove);

    return StepResult.succeeded(
        new ProcessingModel(
            input.rootComponent(),
            input.rootPackage(),
            userScopedModules,
            scopedProvisionMethods,
            stepDefMethods,
            userModules,
            scopeAnnotations,
            rootProvisionMethods,
            input.componentBuilder()));
  }

  /**
   * Returns {@code true} if {@code type} can be written as a class literal ({@code X.class}) in the
   * generated resolver dispatch: a class, primitive or array of those, but not a parameterized
   * type, type variable or wildcard.
   */
  static boolean hasClassLiteral(TypeName type) {
    TypeName component = type;
    while (component instanceof ArrayTypeName array) component = array.componentType();
    return component instanceof ClassName || component.isPrimitive();
  }

  /**
   * Returns {@code module} followed by every module it transitively includes. As in Dagger, the
   * {@code includes} of a module's superclasses count as its own; the superclasses themselves are
   * not added to the tree.
   */
  private static Set<TypeElement> moduleTree(ProcessingContext ctx, TypeElement module) {
    Set<TypeElement> tree = new LinkedHashSet<>();
    List<TypeElement> pending = new ArrayList<>(List.of(module));
    while (!pending.isEmpty()) {
      TypeElement current = pending.removeLast();
      if (!tree.add(current)) continue;
      for (TypeElement type : typeHierarchy(ctx, current)) {
        for (TypeMirror included :
            ctx.annotationUtils.getClassArrayValue(type, ctx.knownTypes.daggerModule, "includes")) {
          TypeElement includedElement =
              (TypeElement) ctx.processingEnv.getTypeUtils().asElement(included);
          if (includedElement != null) pending.add(includedElement);
        }
      }
    }
    return tree;
  }

  /**
   * Returns the {@code @Provides} and {@code @Binds} methods that are members of {@code module}:
   * declared on it, or inherited from a superclass or interface. As in Dagger, inherited members
   * that {@code module} cannot access (private, or package-private in another package) are skipped.
   */
  private static List<ExecutableElement> bindingMethods(ProcessingContext ctx, TypeElement module) {
    List<ExecutableElement> methods = new ArrayList<>();
    for (Element member : ctx.processingEnv.getElementUtils().getAllMembers(module)) {
      if (member.getKind() != ElementKind.METHOD) continue;
      if (!ctx.annotationUtils.hasAnnotation(member, ctx.knownTypes.daggerProvides)
          && !ctx.annotationUtils.hasAnnotation(member, ctx.knownTypes.daggerBinds)) continue;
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
  private static List<TypeElement> typeHierarchy(ProcessingContext ctx, TypeElement type) {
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

  private static boolean declaresScenarioScopedBinding(ProcessingContext ctx, TypeElement module) {
    return bindingMethods(ctx, module).stream()
        .anyMatch(m -> ctx.annotationUtils.hasAnnotation(m, ctx.knownTypes.scenarioScope));
  }

  private static boolean isQualified(ProcessingContext ctx, Element element) {
    return !ctx.annotationUtils
        .findMetaAnnotatedWithAny(
            element.getAnnotationMirrors(),
            ctx.knownTypes.jakartaQualifier,
            ctx.knownTypes.javaxQualifier)
        .isEmpty();
  }

  /**
   * Adds a provision method for an unqualified {@code @ScenarioScope} binding. Qualified bindings
   * are reachable by Dagger via step-definition {@code @Inject} constructors; an unqualified
   * provision method for them would be a missing binding, and the {@code Class<?>}-keyed resolver
   * dispatch could not address them anyway.
   *
   * <p>The return type is resolved as a member of {@code module}, so a method inherited from a
   * generic superclass (e.g. {@code T provide()} in {@code Base<T>}) yields the specialised type.
   */
  private static void addScopedProvisionMethod(
      ProcessingContext ctx,
      ExecutableElement method,
      TypeElement module,
      Map<TypeName, String> provisionMethods) {
    if (isQualified(ctx, method)) return;
    Types types = ctx.processingEnv.getTypeUtils();
    TypeMirror returnType =
        ((ExecutableType) types.asMemberOf((DeclaredType) module.asType(), method)).getReturnType();
    String methodName =
        types.asElement(returnType) instanceof TypeElement returnTypeElement
            ? NamingStrategy.provisionMethodName(returnTypeElement)
            : method.getSimpleName().toString();
    provisionMethods.putIfAbsent(TypeName.get(returnType), methodName);
  }

  /**
   * Reports an error if {@code method}, which lives in a scenario-scoped module tree, carries a
   * scope other than {@code @ScenarioScope}. Such a binding would be installed in the per-scenario
   * subcomponent, where Dagger rejects it. {@code @Reusable} is allowed in any component.
   *
   * @return {@code true} if an error was reported
   */
  private static boolean reportForeignScope(
      ProcessingContext ctx, ExecutableElement method, TypeElement module, TypeElement owner) {
    for (AnnotationMirror scope :
        ctx.annotationUtils.findMetaAnnotatedWithAny(
            method.getAnnotationMirrors(),
            ctx.knownTypes.jakartaScope,
            ctx.knownTypes.javaxScope)) {
      TypeElement scopeType = (TypeElement) scope.getAnnotationType().asElement();
      if (scopeType.equals(ctx.knownTypes.daggerReusable)) continue;
      String location =
          module.equals(owner)
              ? "Module " + module.getQualifiedName() + " declares @ScenarioScope bindings"
              : "Module "
                  + module.getQualifiedName()
                  + " is included by "
                  + owner.getQualifiedName()
                  + ", which declares @ScenarioScope bindings";
      ctx.messager()
          .printMessage(
              Diagnostic.Kind.ERROR,
              "@"
                  + scopeType.getSimpleName()
                  + " binding "
                  + method.getSimpleName()
                  + "() cannot be installed in the per-scenario component. "
                  + location
                  + ", so it is installed there. Move the @"
                  + scopeType.getSimpleName()
                  + " binding to a separate module.",
              method);
      return true;
    }
    return false;
  }
}
