package dev.joss.dagger.cucumber.it;

import dagger.Module;

/**
 * Declares no bindings of its own and only includes {@link LegacyQualifiedScopedModule}, to verify
 * that scoped bindings in included modules are installed in the per-scenario component.
 */
@Module(includes = LegacyQualifiedScopedModule.class)
public final class LegacyScopedModules {}
