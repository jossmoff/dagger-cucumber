package dev.joss.dagger.cucumber.it;

import dagger.Component;
import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;
import jakarta.inject.Singleton;

/**
 * Root Dagger component for the functional integration-test suite. Each module targets a distinct
 * set of library behaviours under test.
 */
@CucumberDaggerConfiguration
@Singleton
@Component(
    modules = {
      AppModule.class,
      ScopedModule.class,
      QualifiedScopedModule.class,
      QualifiedBindsModule.class,
      LegacyScopedModules.class,
      InheritedScopedModule.class,
      GenericScopedModule.class,
      GenericListScopedModule.class,
      InterfaceBindsModule.class,
      MixedScopeModule.class
    })
public interface FunctionalTestConfig {

  /**
   * Declares a setter for {@link MixedScopeModule}, which Dagger requires because the module has a
   * constructor argument. cucumber-dagger splits that module and creates it itself, so the
   * generated wrapper's builder must leave this setter out.
   */
  @Component.Builder
  interface Builder {
    Builder mixedScopeModule(MixedScopeModule module);

    FunctionalTestConfig build();
  }
}
