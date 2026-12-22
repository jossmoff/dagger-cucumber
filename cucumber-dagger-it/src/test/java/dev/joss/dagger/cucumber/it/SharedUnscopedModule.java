package dev.joss.dagger.cucumber.it;

import dagger.Module;
import dagger.Provides;
import jakarta.inject.Named;

/**
 * Unscoped module included both by the root-installed {@link AppModule} and by the scenario-scoped
 * {@link QualifiedScopedModule}, to verify that Dagger accepts a module repeated in the scoped
 * subcomponent when it holds only unscoped bindings.
 */
@Module
public final class SharedUnscopedModule {

  @Provides
  @Named("greeting")
  static String provideGreeting() {
    return "hello";
  }
}
