package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.TypeName;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;

/**
 * Immutable snapshot of everything the processor discovered about the annotated root component in a
 * single processing round. Passed from discovery in {@link CucumberDaggerProcessor} to generation
 * in {@link CucumberDaggerGenerator}.
 *
 * @param rootComponent The {@code @CucumberDaggerConfiguration}-annotated root component interface.
 * @param rootPackage Package of {@link #rootComponent()}; used as the generated-file package.
 * @param userScopedModules User modules installed, unchanged, in the scoped subcomponent: module
 *     trees that declare {@code @ScenarioScope} bindings and no other scoped bindings.
 * @param scopedProvisionMethods Style-B scoped provision methods: return {@link TypeName} → method
 *     name. Backed by a {@link LinkedHashMap} to preserve insertion order for deterministic output.
 * @param stepDefMethods Step-definition provision methods: return {@link TypeName} → method name.
 *     Backed by a {@link LinkedHashMap}.
 * @param userModules Module types declared in the user's {@code @Component(modules = {...})}
 *     attribute.
 * @param scopeAnnotations Scope annotations (e.g. {@code @Singleton}) present on {@link
 *     #rootComponent()}, to be copied onto the generated wrapper component.
 * @param rootProvisionMethods Provision methods declared on the root component interface: return
 *     {@link TypeName} → method name. Used to generate the {@code resolveRoot} dispatch in {@code
 *     GeneratedComponentResolver}. Backed by a {@link LinkedHashMap}.
 * @param componentBuilder the inner {@code @Component.Builder} interface declared on {@link
 *     #rootComponent()}, or {@code null} if the root component declares no such inner type. When
 *     non-null, the generated wrapper component includes a matching {@code @Component.Builder} so
 *     that Dagger generates {@code builder()} on the {@code DaggerXxx} class. At runtime, {@link
 *     dev.joss.dagger.cucumber.internal.DaggerBackend} falls back to {@code builder().build()} when
 *     {@code create()} is absent.
 * @param additionalRootModules User modules installed, unchanged, on the root wrapper component
 *     because they are included by a {@linkplain SplitModule split module} and declare no
 *     {@code @ScenarioScope} bindings anywhere in their tree. Listed modules that stay on the root
 *     are already covered by {@link #userModules()}.
 * @param splitModules User modules that mix {@code @ScenarioScope} with other scoped bindings. Each
 *     is never installed itself; generated delegate modules install its bindings on the root and
 *     scenario sides instead.
 */
record ProcessingModel(
    TypeElement rootComponent,
    String rootPackage,
    List<TypeElement> userScopedModules,
    Map<TypeName, String> scopedProvisionMethods,
    Map<TypeName, String> stepDefMethods,
    List<TypeMirror> userModules,
    List<AnnotationMirror> scopeAnnotations,
    Map<TypeName, String> rootProvisionMethods,
    TypeElement componentBuilder,
    List<TypeElement> additionalRootModules,
    List<SplitModule> splitModules) {

  /** Returns {@code true} if a generated split module needs a shared module instance. */
  boolean needsModuleInstance() {
    return splitModules.stream().anyMatch(SplitModule::needsInstance);
  }
}
