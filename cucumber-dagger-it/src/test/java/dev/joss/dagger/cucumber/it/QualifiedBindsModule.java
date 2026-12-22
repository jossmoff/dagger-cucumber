package dev.joss.dagger.cucumber.it;

import dagger.Binds;
import dagger.Module;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import jakarta.inject.Named;

/**
 * Declares only a qualified {@code @Binds @ScenarioScope} binding, to verify that {@code @Binds}
 * alone is enough for the module to be installed in the per-scenario component.
 */
@Module
public abstract class QualifiedBindsModule {

  @Binds
  @ScenarioScope
  @Named("alias")
  abstract ScopedCounter bindAliasCounter(@Audit ScopedCounter audit);
}
