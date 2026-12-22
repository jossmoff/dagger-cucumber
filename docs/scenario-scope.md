# Scenario scope

`@ScenarioScope` bindings are created once per scenario and discarded when it ends. The next scenario gets fresh instances.

| Scope | Lifetime | Annotation |
|---|---|---|
| `@Singleton` | Entire test run | On `@Provides` method or component |
| `@ScenarioScope` | Single scenario | On `@Provides` or `@Binds` method only |

## Declaring a scoped binding

Add `@ScenarioScope` to a `@Provides` or `@Binds` method in a `@Module`. List that module on your root `@Component`, either directly or through another listed module's `@Module(includes = ...)` (including `includes` and binding methods inherited from a `@Module` superclass). The processor moves the listed module, and everything it includes, into the generated per-scenario subcomponent automatically. A module can also mix `@ScenarioScope` with `@Singleton` bindings; see [Mixing scopes in one module](#mixing-scopes-in-one-module).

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

## Mixing scopes in one module

Group bindings by feature, not by lifetime: one module can declare `@Singleton`, unscoped, `@Reusable` and `@ScenarioScope` bindings, qualified or not.

```java
@Module
public final class ShopModule {
    private final StoreConfig config;

    ShopModule(StoreConfig config) { this.config = config; }

    @Provides @Singleton PriceList priceList() { return new PriceList(config); }

    @Provides @ScenarioScope @Named("primary")
    static Basket primary(PriceList priceList) { return new Basket(priceList); }

    @Provides @ScenarioScope @Named("secondary")
    static Basket secondary(PriceList priceList) { return new Basket(priceList); }
}
```

Dagger installs a module whole into one component, so the processor splits a mixed module for you. It never installs `ShopModule` itself. Instead, it generates, in the module's package:

- `ShopModule_CucumberRootBindings`, installed on the root component, with the module's non-`@ScenarioScope` bindings.
- `ShopModule_CucumberScenarioBindings`, installed in the per-scenario subcomponent, with its `@ScenarioScope` bindings.

Each generated method copies the original's annotations and calls it, or redeclares it for `@Binds`, `@BindsOptionalOf` and `@Multibinds`. Modules that a mixed module includes keep their own placement, and are included from the generated module in the same package (so package-private modules stay accessible):

- A module with no `@ScenarioScope` bindings stays on the root. If one of its unscoped bindings needs something that only exists per scenario, it is split too, together with every module on the include path down to it, so that binding can move. This applies however deeply it is included.
- A module with only `@ScenarioScope` (and unscoped) bindings goes to the subcomponent.
- A mixed module is split in turn.

A mixed module's `includes` must already exist when the processor runs, so don't include a module that another annotation processor generates; you'll get a clear error if you do.

**Instance methods and constructor arguments.** If a mixed module has instance (non-static) `@Provides` methods, the processor creates the module once per test run and shares it between both halves. Its constructor parameters are injected from the root component, just like an `@Inject` constructor's, so they can come from `@BindsInstance` values, `@Singleton` bindings or other modules. The module needs exactly one non-private constructor. If your root component declares no scope, the generated wrapper takes the scope of the mixed module's root-side bindings (or `@Singleton`), so they and the shared instance fit it. A constructor that throws a checked exception is wrapped, and the exception is rethrown as an `IllegalStateException`. A `@Component.Builder` setter for a mixed module is left out of the generated builder, because cucumber-dagger creates that module itself.

**Unscoped bindings.** An unscoped or `@Reusable` binding in a mixed module goes to the root side, so that `@Singleton` bindings can use it, unless it needs something that only exists per scenario. Then it moves to the per-scenario side. That covers a dependency on a per-scenario binding directly, through `Provider`/`Lazy`, or through an unscoped `@Inject` class (constructor and injected members). It also covers a `Set`/`Map` multibinding or a `@BindsOptionalOf` optional that is only available per scenario. When the root also has the collection or optional, the binding stays on the root, and Dagger itself re-resolves it for scenario requests so it sees the per-scenario contributions. Explicit bindings, including `@BindsInstance` values on your component builder, take precedence over `@Inject` constructors, and qualifiers are compared by value, so `@Named` and `@Named("")` match. A `@Singleton` binding that depends on a per-scenario binding is reported as a compile error.

**Subcomponents.** A mixed module's `@Module(subcomponents = ...)` declarations are kept on the generated root-side module, so their builders stay injectable everywhere.

## Constraints

| Constraint | Detail |
|---|---|
| Method-level only | Annotating a class with `@ScenarioScope` has no effect; use `@Provides` or `@Binds` methods |
| No root-to-scenario dependencies | A `@Singleton` (or other root-scoped) binding cannot depend on a `@ScenarioScope` binding, because it outlives every scenario |
| Mixed modules with instance methods | Need exactly one non-private constructor; its parameters are injected from the root component |
| Inherited methods in mixed modules | A binding method a mixed module inherits from a superclass in another package must be `public`, so the generated code can call it |
| One suite per JVM | Running multiple independent Cucumber test runs concurrently in the same JVM is not supported (`ObjectFactoryHolder` is a JVM-wide singleton) |
