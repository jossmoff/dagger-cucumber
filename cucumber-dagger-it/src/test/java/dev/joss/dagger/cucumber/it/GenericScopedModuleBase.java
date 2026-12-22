package dev.joss.dagger.cucumber.it;

import dagger.Module;
import dagger.Provides;
import dev.joss.dagger.cucumber.api.ScenarioScope;

/**
 * Generic superclass of {@link GenericScopedModule}. Its unqualified {@code @ScenarioScope} binding
 * returns the type variable {@code T}, which the processor must resolve to the subclass's type
 * argument when generating the scoped provision method.
 *
 * @param <T> the bound type, fixed by the subclass
 */
@Module
public abstract class GenericScopedModuleBase<T> {

  @Provides
  @ScenarioScope
  T provide() {
    return create();
  }

  abstract T create();
}
