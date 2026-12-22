package dev.joss.dagger.cucumber.processor;

import java.util.List;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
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
 * @param constructor the constructor used to create module instances, or {@code null} if the module
 *     has no instance {@code @Provides} methods
 * @param rootSubcomponents the {@code @Module(subcomponents = ...)} declared by the module or its
 *     superclasses that stay on the root side
 * @param scenarioSubcomponents declared subcomponents that need per-scenario bindings, declared on
 *     the scenario side instead
 * @param listed whether the module is listed on the root component itself, rather than included by
 *     another split module
 * @param mixesScopes whether the module's own tree mixes {@code @ScenarioScope} with other scopes;
 *     {@code false} for an unscoped module split only because a mixed module includes it and a
 *     binding in its tree needs the scenario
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
    List<TypeMirror> rootSubcomponents,
    List<TypeMirror> scenarioSubcomponents,
    boolean listed,
    boolean mixesScopes,
    List<TypeElement> rootIncludes,
    List<TypeElement> scenarioIncludes,
    List<TypeElement> splitIncludes) {

  /**
   * Returns {@code true} if a root-side binding is an instance method, so a module instance is
   * created once for the root component.
   */
  boolean rootInstance() {
    return hasInstanceMethod(rootMethods);
  }

  /**
   * Returns {@code true} if a scenario-side binding is an instance method, so a module instance is
   * created once per scenario, as Dagger does for a module installed in a subcomponent.
   */
  boolean scenarioInstance() {
    return hasInstanceMethod(scenarioMethods);
  }

  /** Returns {@code true} if a binding in {@code methods} is called on a module instance. */
  static boolean hasInstanceMethod(List<ExecutableElement> methods) {
    return methods.stream().anyMatch(SplitModule::isInstanceMethod);
  }

  static boolean isInstanceMethod(ExecutableElement method) {
    return !method.getModifiers().contains(Modifier.STATIC)
        && !method.getModifiers().contains(Modifier.ABSTRACT);
  }
}
