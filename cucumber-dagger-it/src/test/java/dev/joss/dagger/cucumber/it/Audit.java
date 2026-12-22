package dev.joss.dagger.cucumber.it;

import jakarta.inject.Qualifier;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Custom qualifier used to verify that user-defined qualifiers work on scoped bindings. */
@Qualifier
@Documented
@Retention(RetentionPolicy.RUNTIME)
public @interface Audit {}
