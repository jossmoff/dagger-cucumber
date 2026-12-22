package dev.joss.dagger.cucumber.it;

import dagger.Module;

/**
 * Declares nothing itself. Its scenario-scoped bindings come from {@link
 * InheritedScopedModuleBase}: one inherited binding method and one module included by the
 * superclass.
 */
@Module
public final class InheritedScopedModule extends InheritedScopedModuleBase {}
