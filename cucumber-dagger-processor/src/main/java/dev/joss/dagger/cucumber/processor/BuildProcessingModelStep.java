package dev.joss.dagger.cucumber.processor;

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
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;

/**
 * Pipeline step 4 - assembles the final {@link ProcessingModel} from the data collected by earlier
 * steps.
 *
 * <p>Responsibilities:
 *
 * <ul>
 *   <li>Scans each module listed in the root {@code @Component}, together with every module it
 *       transitively includes, for {@code @Provides}/{@code @Binds} {@code @ScenarioScope} methods.
 *       A listed module whose include tree declares any such method is installed in the scoped
 *       subcomponent instead of the root component.
 *   <li>Builds a scoped provision method for each unqualified {@code @ScenarioScope} binding.
 *       Qualified bindings ({@code @Named} or any {@code jakarta}/{@code javax} {@code @Qualifier})
 *       get no provision method; Dagger injects them into step-definition constructors directly.
 *   <li>Reports a compile error when a scenario-scoped module tree also declares bindings with
 *       another scope (e.g. {@code @Singleton}), or shares a module with the root component.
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

    // Every module in a scenario-scoped tree, mapped to the listed module that owns the tree,
    // and every module that stays on the root component, mapped likewise.
    Map<TypeElement, TypeElement> scopedTreeOwners = new LinkedHashMap<>();
    Map<TypeElement, TypeElement> rootTreeOwners = new LinkedHashMap<>();

    for (TypeMirror moduleMirror : userModules) {
      TypeElement listedModule =
          (TypeElement) ctx.processingEnv.getTypeUtils().asElement(moduleMirror);
      if (listedModule == null) continue;

      Set<TypeElement> tree = moduleTree(ctx, listedModule);
      boolean scoped = tree.stream().anyMatch(m -> declaresScenarioScopedBinding(ctx, m));
      for (TypeElement module : tree) {
        (scoped ? scopedTreeOwners : rootTreeOwners).putIfAbsent(module, listedModule);
      }
      if (!scoped) continue;

      userScopedModules.add(listedModule);
      for (TypeElement module : tree) {
        for (ExecutableElement method : bindingMethods(ctx, module)) {
          if (ctx.annotationUtils.hasAnnotation(method, ctx.knownTypes.scenarioScope)) {
            addScopedProvisionMethod(ctx, method, scopedProvisionMethods);
          } else {
            hasErrors |= reportForeignScope(ctx, method, module, listedModule);
          }
        }
      }
    }

    // A module reachable from both trees would be installed in the root component and again in
    // its subcomponent, which Dagger rejects as a repeated module.
    for (Map.Entry<TypeElement, TypeElement> entry : scopedTreeOwners.entrySet()) {
      TypeElement rootOwner = rootTreeOwners.get(entry.getKey());
      if (rootOwner == null) continue;
      ctx.messager()
          .printMessage(
              Diagnostic.Kind.ERROR,
              "Module "
                  + entry.getKey().getQualifiedName()
                  + " is included by scenario-scoped module "
                  + entry.getValue().getQualifiedName()
                  + " and by root module "
                  + rootOwner.getQualifiedName()
                  + ". A module cannot be installed in both the root and the per-scenario"
                  + " component; split it so each tree includes its own bindings.",
              entry.getKey());
      hasErrors = true;
    }

    if (hasErrors) return StepResult.failed();

    // Collect abstract zero-argument provision methods on the root component interface for
    // resolveRoot dispatch in GeneratedComponentResolver. Qualified provision methods are skipped:
    // the Class<?>-keyed dispatch cannot tell them apart from an unqualified binding of that type.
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
      rootProvisionMethods.put(
          TypeName.get(method.getReturnType()), method.getSimpleName().toString());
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

  /** Returns {@code module} followed by every module it transitively includes. */
  private static Set<TypeElement> moduleTree(ProcessingContext ctx, TypeElement module) {
    Set<TypeElement> tree = new LinkedHashSet<>();
    List<TypeElement> pending = new ArrayList<>(List.of(module));
    while (!pending.isEmpty()) {
      TypeElement current = pending.removeLast();
      if (!tree.add(current)) continue;
      for (TypeMirror included :
          ctx.annotationUtils.getClassArrayValue(
              current, ctx.knownTypes.daggerModule, "includes")) {
        TypeElement includedElement =
            (TypeElement) ctx.processingEnv.getTypeUtils().asElement(included);
        if (includedElement != null) pending.add(includedElement);
      }
    }
    return tree;
  }

  /**
   * Returns the {@code @Provides} and {@code @Binds} methods declared directly on {@code module}.
   */
  private static List<ExecutableElement> bindingMethods(ProcessingContext ctx, TypeElement module) {
    List<ExecutableElement> methods = new ArrayList<>();
    for (Element enclosed : module.getEnclosedElements()) {
      if (enclosed.getKind() != ElementKind.METHOD) continue;
      if (ctx.annotationUtils.hasAnnotation(enclosed, ctx.knownTypes.daggerProvides)
          || ctx.annotationUtils.hasAnnotation(enclosed, ctx.knownTypes.daggerBinds)) {
        methods.add((ExecutableElement) enclosed);
      }
    }
    return methods;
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
   */
  private static void addScopedProvisionMethod(
      ProcessingContext ctx, ExecutableElement method, Map<TypeName, String> provisionMethods) {
    if (isQualified(ctx, method)) return;
    TypeName returnTypeName = TypeName.get(method.getReturnType());
    TypeElement returnTypeElement =
        (TypeElement) ctx.processingEnv.getTypeUtils().asElement(method.getReturnType());
    String methodName =
        returnTypeElement != null
            ? NamingStrategy.provisionMethodName(returnTypeElement)
            : method.getSimpleName().toString();
    provisionMethods.putIfAbsent(returnTypeName, methodName);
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
