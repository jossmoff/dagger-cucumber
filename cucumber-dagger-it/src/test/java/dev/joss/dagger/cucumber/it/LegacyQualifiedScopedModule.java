package dev.joss.dagger.cucumber.it;

import dagger.Module;
import dagger.Provides;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import java.util.concurrent.atomic.AtomicInteger;
import javax.inject.Named;

/**
 * Included by {@link LegacyScopedModules} rather than listed on the component. Its scoped binding
 * uses the legacy {@code javax.inject.Named} qualifier on a type with no unqualified binding, so
 * mistaking it for an unqualified binding would fail Dagger compilation.
 */
@Module
public final class LegacyQualifiedScopedModule {

  @Provides
  @ScenarioScope
  @Named("legacy")
  static AtomicInteger provideLegacyCounter() {
    return new AtomicInteger();
  }
}
