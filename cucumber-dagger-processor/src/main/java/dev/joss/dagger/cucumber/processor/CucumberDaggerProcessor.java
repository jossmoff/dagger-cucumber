package dev.joss.dagger.cucumber.processor;

import com.google.auto.service.AutoService;
import com.palantir.javapoet.TypeName;
import dev.joss.dagger.cucumber.processor.pipeline.Pipeline;
import dev.joss.dagger.cucumber.processor.pipeline.StepResult;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;

/**
 * Annotation processor that generates the Dagger subcomponent wiring needed by the cucumber-dagger
 * runtime.
 *
 * <p>Triggered by {@code @CucumberDaggerConfiguration}. For each annotated root component interface
 * it generates the following source files in the same package:
 *
 * <ul>
 *   <li><strong>{@code GeneratedScopedModule}</strong> - a Dagger {@code @Module} that optionally
 *       includes any user modules that contain {@code @Provides @ScenarioScope} methods.
 *   <li><strong>{@code GeneratedScopedComponent}</strong> - a Dagger {@code @Subcomponent} scoped
 *       with {@code @ScenarioScope} that declares provision methods for all scenario-scoped types
 *       and step-definition classes discovered in the glue package.
 *   <li><strong>{@code CucumberDaggerModule}</strong> - the module that declares the subcomponent
 *       and provides the raw-type {@code ScenarioScopedComponent.Builder} binding needed by the
 *       runtime.
 *   <li><strong>{@code GeneratedCucumber{UserSimpleName}}</strong> - a wrapper {@code @Component}
 *       that combines the user's modules with {@code CucumberDaggerModule} and extends the user's
 *       root interface so Dagger generates implementations for its provision methods.
 *   <li><strong>{@code dev.joss.dagger.cucumber.generated.GeneratedComponentResolver}</strong> - a
 *       type-dispatching {@code ComponentResolver} implementation that replaces all runtime
 *       reflection for component type dispatch.
 *   <li><strong>{@code META-INF/services/…CucumberDaggerComponent}</strong> - service file entry
 *       pointing to the Dagger-generated factory for the wrapper component.
 * </ul>
 *
 * <p>All discovery and validation logic lives in four discrete pipeline steps:
 *
 * <ol>
 *   <li>{@link FindRootComponentStep} - locates and validates the root component interface.
 *   <li>{@link DetectComponentBuilderStep} - optionally detects an inner {@code @Component.Builder}
 *       and branches generation accordingly.
 *   <li>{@link CollectStepDefsStep} - finds step-definition classes.
 *   <li>{@link BuildProcessingModelStep} - assembles the {@link ProcessingModel} for generation.
 * </ol>
 *
 * <p>The last step defers to a later round while a module class literal does not resolve yet (for
 * example, a module another annotation processor generates), since modules are laid out by
 * everything they include.
 */
@AutoService(Processor.class)
@SupportedAnnotationTypes("dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration")
public final class CucumberDaggerProcessor extends AbstractProcessor {

  /** Creates a new {@code CucumberDaggerProcessor}. Required by the annotation-processor SPI. */
  public CucumberDaggerProcessor() {}

  private KnownTypes knownTypes;
  private AnnotationUtils annotationUtils;
  private CucumberDaggerGenerator generator;

  @Override
  public synchronized void init(javax.annotation.processing.ProcessingEnvironment processingEnv) {
    super.init(processingEnv);
    knownTypes = new KnownTypes(processingEnv);
    annotationUtils = new AnnotationUtils(processingEnv);
    generator = new CucumberDaggerGenerator(processingEnv);
  }

  @Override
  public SourceVersion getSupportedSourceVersion() {
    return processingEnv.getSourceVersion();
  }

  /**
   * Input of {@link BuildProcessingModelStep} deferred to a later round, e.g. until a module
   * another processor generates exists. Kept by name, as elements from an earlier round should not
   * be reused.
   */
  private record Deferred(
      String rootComponent,
      String rootPackage,
      Map<TypeName, String> stepDefMethods,
      String componentBuilder) {}

  private Deferred deferred;

  @Override
  public boolean process(Set<? extends TypeElement> _annotations, RoundEnvironment roundEnv) {
    if (knownTypes.cucumberDaggerConfiguration == null) return false;
    if (deferred != null) {
      retryDeferred(roundEnv);
      return false;
    }
    if (roundEnv.processingOver()) return false;

    Set<? extends Element> annotated =
        roundEnv.getElementsAnnotatedWith(knownTypes.cucumberDaggerConfiguration);
    if (annotated.isEmpty()) return false;

    ProcessingContext ctx =
        new ProcessingContext(
            processingEnv, roundEnv, knownTypes, annotationUtils, /* mayDefer= */ true);

    StepResult<CollectedStepDefs> collected =
        Pipeline.<ProcessingContext, Set<? extends Element>>of(ctx, annotated)
            .pipe(new FindRootComponentStep())
            .pipe(new DetectComponentBuilderStep())
            .pipe(new CollectStepDefsStep())
            .result();
    if (collected.status() == StepResult.Status.SUCCEEDED) buildAndGenerate(ctx, collected.value());
    return false;
  }

  /**
   * Retries a deferred model build. In the final round deferring is no longer possible, so the step
   * reports what is still missing instead.
   */
  private void retryDeferred(RoundEnvironment roundEnv) {
    Elements elements = processingEnv.getElementUtils();
    CollectedStepDefs input =
        new CollectedStepDefs(
            elements.getTypeElement(deferred.rootComponent()),
            deferred.rootPackage(),
            deferred.stepDefMethods(),
            deferred.componentBuilder() == null
                ? null
                : elements.getTypeElement(deferred.componentBuilder()));
    ProcessingContext ctx =
        new ProcessingContext(
            processingEnv, roundEnv, knownTypes, annotationUtils, !roundEnv.processingOver());
    buildAndGenerate(ctx, input);
  }

  private void buildAndGenerate(ProcessingContext ctx, CollectedStepDefs input) {
    StepResult<ProcessingModel> result = new BuildProcessingModelStep().execute(ctx, input);
    if (result.isDeferred()) {
      // The user's component may list CucumberDaggerModule itself. Its content does not depend on
      // the layout, so write it now: waiting for a class only this processor generates would never
      // end. Otherwise leave it, as it refers to types only generated once the layout succeeds.
      if (ModuleLayout.mayNameOwnModule(ctx, input.rootComponent())) {
        generator.generateCucumberDaggerModule(input.rootPackage(), input.rootComponent());
      }
      deferred =
          new Deferred(
              input.rootComponent().getQualifiedName().toString(),
              input.rootPackage(),
              input.stepDefMethods(),
              input.componentBuilder() == null
                  ? null
                  : input.componentBuilder().getQualifiedName().toString());
      return;
    }
    deferred = null;
    if (!result.isFailed()) generator.generate(result.value());
  }
}
