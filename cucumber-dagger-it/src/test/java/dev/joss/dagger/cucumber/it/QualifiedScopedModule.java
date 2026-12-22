package dev.joss.dagger.cucumber.it;

import dagger.Module;
import dagger.Provides;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import jakarta.inject.Named;

/**
 * Scoped module covering qualified per-scenario bindings of the same type:
 *
 * <ul>
 *   <li>{@code @Provides @ScenarioScope @Named(...)}: two {@link ScopedCounter} bindings told apart
 *       by {@code @Named}.
 *   <li>{@code @Provides @ScenarioScope @Audit}: a {@link ScopedCounter} binding with a custom
 *       {@code @Qualifier}.
 * </ul>
 *
 * <p>It also includes {@link SharedUnscopedModule}, which {@link AppModule} includes too. These
 * bindings coexist with the unqualified {@link ScopedCounter} binding in {@link ScopedModule}.
 */
@Module(includes = SharedUnscopedModule.class)
public final class QualifiedScopedModule {

  @Provides
  @ScenarioScope
  @Named("primary")
  static ScopedCounter providePrimaryCounter() {
    return new ScopedCounter();
  }

  @Provides
  @ScenarioScope
  @Named("secondary")
  static ScopedCounter provideSecondaryCounter() {
    return new ScopedCounter();
  }

  @Provides
  @ScenarioScope
  @Audit
  static ScopedCounter provideAuditCounter() {
    return new ScopedCounter();
  }
}
