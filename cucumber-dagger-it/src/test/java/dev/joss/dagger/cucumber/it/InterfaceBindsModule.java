package dev.joss.dagger.cucumber.it;

import dagger.Module;

/** Declares nothing itself; its scoped binding is inherited from {@link InterfaceBindsContract}. */
@Module
public abstract class InterfaceBindsModule implements InterfaceBindsContract {}
