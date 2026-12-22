package dev.joss.dagger.cucumber.it;

import dagger.Module;
import java.util.ArrayList;
import java.util.List;

/**
 * Binds a per-scenario {@code List<String>} through {@link GenericScopedModuleBase}, so the
 * inherited binding's type is parameterized. It is injectable, but has no class literal for the
 * generated class-keyed dispatch.
 */
@Module
public final class GenericListScopedModule extends GenericScopedModuleBase<List<String>> {

  @Override
  List<String> create() {
    return new ArrayList<>();
  }
}
