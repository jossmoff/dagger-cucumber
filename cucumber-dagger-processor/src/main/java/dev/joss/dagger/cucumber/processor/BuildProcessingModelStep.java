package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.ArrayTypeName;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.TypeName;
import dev.joss.dagger.cucumber.processor.pipeline.ProcessingStep;
import dev.joss.dagger.cucumber.processor.pipeline.StepResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Pipeline step 4 - assembles the final {@link ProcessingModel} from the data collected by earlier
 * steps.
 *
 * <p>Responsibilities:
 *
 * <ul>
 *   <li>Lays out the user's modules with {@link ModuleLayout}: which stay on the root component,
 *       which are installed in the scoped subcomponent, and which mix {@code @ScenarioScope} with
 *       other scopes and so are split between the two.
 *   <li>Collects unqualified zero-argument provision methods declared on the root component
 *       interface for use in the generated {@code resolveRoot} dispatch.
 *   <li>Copies scope annotations (e.g. {@code @Singleton}) from the root component to the model.
 * </ul>
 */
final class BuildProcessingModelStep
    implements ProcessingStep<ProcessingContext, CollectedStepDefs, ProcessingModel> {

  @Override
  public StepResult<ProcessingModel> execute(ProcessingContext ctx, CollectedStepDefs input) {
    List<TypeMirror> userModules =
        ctx.annotationUtils.getClassArrayValue(
            input.rootComponent(), ctx.knownTypes.daggerComponent, "modules");

    ModuleLayout.Result layout =
        ModuleLayout.build(ctx, input.rootComponent(), userModules, input.componentBuilder());
    if (layout.deferred()) return StepResult.deferred();
    if (layout.failed()) return StepResult.failed();

    // Parameterized bindings (e.g. List<String>) stay injectable through Dagger, but have no class
    // literal for the Class<?>-keyed resolver dispatch, so they get no provision method.
    Map<TypeName, String> scopedProvisionMethods =
        new LinkedHashMap<>(layout.scopedProvisionMethods());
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
      if (ModuleLayout.isQualified(ctx, method)) continue;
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
            layout.scenarioModules(),
            scopedProvisionMethods,
            stepDefMethods,
            userModules,
            scopeAnnotations,
            rootProvisionMethods,
            input.componentBuilder(),
            layout.splitModules(),
            layout.splitRootScopes(),
            layout.modulesNotOnRoot()));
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
}
