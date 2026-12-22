package dev.joss.dagger.cucumber.it;

import dagger.Module;
import dagger.Provides;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import jakarta.inject.Named;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Superclass of {@link InheritedScopedModule}. Its scoped binding and its {@code includes} only
 * reach the component through inheritance, to verify that both are found.
 */
@Module(includes = InheritedIncludedScopedModule.class)
public abstract class InheritedScopedModuleBase {

  @Provides
  @ScenarioScope
  @Named("inheritedMethod")
  static AtomicLong provideInheritedMethodCounter() {
    return new AtomicLong();
  }
}
