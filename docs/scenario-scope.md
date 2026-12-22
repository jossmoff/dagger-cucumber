# Scenario scope

`@ScenarioScope` bindings are created once per scenario and discarded when it ends. The next scenario gets fresh instances.

| Scope | Lifetime | Annotation |
|---|---|---|
| `@Singleton` | Entire test run | On `@Provides` method or component |
| `@ScenarioScope` | Single scenario | On `@Provides` or `@Binds` method only |

## Declaring a scoped binding

Add `@ScenarioScope` to a `@Provides` or `@Binds` method in a `@Module`. List that module on your root `@Component`, either directly or through another listed module's `@Module(includes = ...)` (including `includes` and binding methods inherited from a `@Module` superclass). The processor moves the listed module, and everything it includes, into the generated per-scenario subcomponent automatically.

```java
@Module
public final class ScenarioModule {

    @Provides
    @ScenarioScope
    static Basket provideBasket(PriceList priceList) {
        return new Basket(priceList);
    }
}
```

## Sharing state between step definitions

Two step definition classes injecting the same `@ScenarioScope` type receive the **same instance** within one scenario. Mutations in one class are visible in another.

```java
// Both receive the same Basket instance for the current scenario
public final class AddItemSteps {
    @Inject AddItemSteps(Basket basket) { ... }
}

public final class TotalSteps {
    @Inject TotalSteps(Basket basket) { ... }
}
```

## Cross-scope dependencies

A `@ScenarioScope` binding may depend on a `@Singleton` binding. The reverse is not valid — Dagger reports a scope violation at compile time.

```mermaid
graph LR
    S["@Singleton — PriceList"] --> B["@ScenarioScope — Basket"]
```

## Parallel execution

cucumber-dagger supports **thread-level parallelism** (Cucumber's default parallel model).

Enable it in `src/test/resources/junit-platform.properties`:

```properties
cucumber.execution.parallel.enabled=true
cucumber.execution.parallel.config.strategy=fixed
cucumber.execution.parallel.config.fixed.parallelism=4
```

**Why it is safe:** `DaggerObjectFactory` stores the per-scenario subcomponent in a `ThreadLocal`. When Cucumber dispatches a scenario to a worker thread, `buildWorld()` writes to that thread's slot and `disposeWorld()` clears it. Concurrent scenarios on different threads each see their own `ScenarioScopedComponent` and cannot observe each other's state.

**`@Singleton` bindings** are shared across all threads (and all scenarios) for the lifetime of the test run. This is correct and expected — singletons are inherently shared. Ensure that any singleton you provide is thread-safe if it carries mutable state.

**`ObjectFactoryHolder` constraint:** `ObjectFactoryHolder` is a single-JVM-wide registry. It holds a reference to the single `DaggerObjectFactory` that Cucumber creates via the `ObjectFactory` SPI — there is always exactly one factory per test run. Parallel scenarios all share this factory, which is safe because the per-scenario state is in `ThreadLocal` fields. Do not attempt to run multiple independent Cucumber suites in the same JVM concurrently.

## Qualified bindings

Use a qualifier to provide several scenario-scoped bindings of the same type. Any qualifier Dagger accepts works: `@Named` or your own `@Qualifier`, from `jakarta.inject` or the legacy `javax.inject`, on `@Provides` or `@Binds` methods:

```java
@Provides @ScenarioScope @Named("primary")
static Basket providePrimaryBasket(PriceList priceList) { return new Basket(priceList); }

@Provides @ScenarioScope @Named("secondary")
static Basket provideSecondaryBasket(PriceList priceList) { return new Basket(priceList); }
```

Inject them with the matching qualifier:

```java
public final class BasketSteps {
    @Inject
    public BasketSteps(@Named("primary") Basket primary, @Named("secondary") Basket secondary) { ... }
}
```

Each qualified binding is a separate per-scenario instance, shared by every injection site in that scenario. Qualified bindings are wired by Dagger into step-definition constructors and other bindings. Cucumber never looks them up by class, so they get no provision method on the generated scoped component.

## Constraints

| Constraint | Detail |
|---|---|
| Method-level only | Annotating a class with `@ScenarioScope` has no effect; use `@Provides` or `@Binds` methods |
| One scope per module tree | A listed module whose tree (the module plus everything it includes) declares any `@ScenarioScope` binding is installed in the per-scenario component as a whole. That tree cannot also declare `@Singleton` (or other non-`@Reusable` scoped) bindings; keep those in a separate module. Unscoped and `@Reusable` bindings are fine, including in a module that the root side also includes. |
| One suite per JVM | Running multiple independent Cucumber test runs concurrently in the same JVM is not supported (`ObjectFactoryHolder` is a JVM-wide singleton) |
