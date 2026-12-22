package dev.joss.dagger.cucumber.it;

import dagger.Binds;
import dagger.Module;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import jakarta.inject.Named;

/**
 * An interface module declaring a {@code @Binds @ScenarioScope} method that {@link
 * InterfaceBindsModule} only inherits. It is not listed on the component itself, so the processor
 * must find the binding through inheritance.
 */
@Module
public interface InterfaceBindsContract {

  @Binds
  @ScenarioScope
  @Named("interfaceAlias")
  ScopedCounter bindInterfaceAlias(@Named("secondary") ScopedCounter secondary);
}
