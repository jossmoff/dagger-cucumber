package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.TypeName;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * @param userScopedModules Listed user modules installed, unchanged, in the scoped subcomponent:
 *     module trees that declare {@code @ScenarioScope} bindings and no other scoped bindings.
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
 * @param splitModules User modules (listed, or included by another split module) that mix
 *     {@code @ScenarioScope} with other scoped bindings. Each is never installed itself; generated
 *     delegate modules install its bindings on the root and scenario sides instead.
 * @param splitRootScopes the distinct scopes of scoped bindings installed on the root through split
 *     modules (e.g. {@code Singleton}). Applied to the wrapper when {@link #rootComponent()} has no
 *     scope, so those bindings, and the root module instances, fit the root component.
 * @param modulesNotOnRoot modules the wrapper never installs on the root component (split modules,
 *     and modules only installed per scenario). A setter for one of them on the user's builder is
 *     dropped from the wrapper's builder, which Dagger would otherwise reject.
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
    List<SplitModule> splitModules,
    List<AnnotationMirror> splitRootScopes,
    Set<TypeElement> modulesNotOnRoot) {

  /** Returns {@code true} if a split module is instantiated once for the root component. */
  boolean needsRootModuleInstance() {
    return splitModules.stream().anyMatch(SplitModule::rootInstance);
  }
}
