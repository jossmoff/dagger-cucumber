package dev.joss.dagger.cucumber.api;

import jakarta.inject.Scope;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Dagger scope annotation for objects whose lifetime matches a single Cucumber scenario.
 *
 * <p>A new instance is created at the start of each scenario and discarded when the scenario ends.
 *
 * <p>Apply {@code @ScenarioScope} to a {@code @Provides} or {@code @Binds} method inside a Dagger
 * {@code @Module} that is listed in the root {@code @Component}, directly or through another listed
 * module's {@code includes}. The annotation processor installs that module tree in the generated
 * scoped subcomponent and exposes the return type of each unqualified binding as a provision
 * method.
 *
 * <p>A module may mix {@code @ScenarioScope} with {@code @Singleton}, unscoped and
 * {@code @Reusable} bindings. The processor then splits it: its {@code @ScenarioScope} bindings are
 * installed in the scoped subcomponent and the rest on the root component, through generated
 * delegate modules. A module with instance {@code @Provides} methods is created by the processor,
 * as Dagger would: once for the root component and once per scenario, with its constructor
 * parameters injected.
 *
 * <p>Qualified bindings ({@code @Named} or any custom {@code jakarta.inject} or {@code
 * javax.inject} {@code @Qualifier}) are also supported. They get no provision method, so they
 * cannot be looked up by class through the object factory, but Dagger injects them wherever the
 * qualified type is requested, for example in step-definition constructors.
 *
 * <pre>{@code
 * @Module
 * public class ScenarioModule {
 *
 *   @Provides
 *   @ScenarioScope
 *   static Basket provideBasket(PriceList priceList, Discount discount) {
 *     return new Basket(priceList, discount);
 *   }
 * }
 * }</pre>
 *
 * <p><strong>Note on {@code @Target}:</strong> this annotation permits {@code ElementType.TYPE}
 * because Dagger requires scope annotations to be applicable to types in order to annotate the
 * generated {@code GeneratedScopedComponent} subcomponent. User code should only apply
 * {@code @ScenarioScope} to {@code @Provides} methods; placing it on a class has no effect and the
 * annotation processor does not process class-level usage.
 */
@Scope
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface ScenarioScope {}
