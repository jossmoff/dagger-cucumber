package dev.joss.dagger.cucumber.it;

import dagger.Module;
import java.util.concurrent.atomic.AtomicLong;

/** Binds an unqualified per-scenario {@link AtomicLong} through {@link GenericScopedModuleBase}. */
@Module
public final class GenericScopedModule extends GenericScopedModuleBase<AtomicLong> {

  @Override
  AtomicLong create() {
    return new AtomicLong();
  }
}
