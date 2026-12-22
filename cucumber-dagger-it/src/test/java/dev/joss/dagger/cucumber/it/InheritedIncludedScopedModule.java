package dev.joss.dagger.cucumber.it;

import dagger.Module;
import dagger.Provides;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import jakarta.inject.Named;
import java.util.concurrent.atomic.AtomicLong;

/** Included by {@link InheritedScopedModuleBase}, a superclass of the listed module. */
@Module
public final class InheritedIncludedScopedModule {

  @Provides
  @ScenarioScope
  @Named("inheritedInclude")
  static AtomicLong provideInheritedIncludeCounter() {
    return new AtomicLong();
  }
}
