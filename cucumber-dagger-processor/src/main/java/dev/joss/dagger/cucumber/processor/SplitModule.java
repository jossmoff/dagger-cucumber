package dev.joss.dagger.cucumber.processor;

import java.util.List;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;

/**
 * A user module that mixes {@code @ScenarioScope} bindings with bindings of another scope (e.g.
 * {@code @Singleton}). Dagger installs a module whole into one component, so the module itself is
 * never installed. Instead, {@link SplitModuleGenerator} generates a root-side and a scenario-side
 * delegate module for its bindings.
 *
 * @param module the user module being split
 * @param rootMethods binding methods (declared or inherited) installed on the root wrapper
 *     component
 * @param scenarioMethods binding methods installed in the per-scenario subcomponent
 * @param constructor the constructor used to create the single shared module instance, or {@code
 *     null} if the module has no instance {@code @Provides} methods
 * @param subcomponents the {@code @Module(subcomponents = ...)} declared by the module or its
 *     superclasses, kept on the generated root-side module
 * @param listed whether the module is listed on the root component itself, rather than included by
 *     another split module
 * @param rootIncludes modules it includes that stay on the root, unchanged; included from the
 *     generated root-side module, which lives in the same package and so can reach package-private
 *     modules
 * @param scenarioIncludes modules it includes that go to the scenario component, unchanged;
 *     included from the generated scenario-side module
 * @param splitIncludes modules it includes that are split in turn; their generated halves are
 *     included from the matching halves of this module
 */
record SplitModule(
    TypeElement module,
    List<ExecutableElement> rootMethods,
    List<ExecutableElement> scenarioMethods,
    ExecutableElement constructor,
    List<TypeMirror> subcomponents,
    boolean listed,
    List<TypeElement> rootIncludes,
    List<TypeElement> scenarioIncludes,
    List<TypeElement> splitIncludes) {

  /** Returns {@code true} if the module has instance {@code @Provides} methods. */
  boolean needsInstance() {
    return constructor != null;
  }
}
