# Troubleshooting

## Quick reference

| Error | Likely cause |
|---|---|
| `Type X is not provided by any component` | Missing `@Inject` constructor or wrong package |
| `GeneratedComponentResolver not found` | Processor not configured or `@CucumberDaggerConfiguration` missing |
| `Only one @CucumberDaggerConfiguration is allowed` | Two interfaces annotated |
| `@CucumberDaggerConfiguration can only be applied to interfaces` | Annotation on a class |
| `@Singleton binding ...() cannot be installed in the per-scenario component` | `@Singleton` and `@ScenarioScope` bindings in the same module tree |
| `Module X is included by scenario-scoped module Y and by root module Z` | One module included by both a scenario-scoped and a root module |
| `has neither a static create() nor a static builder() method` | `dagger-compiler` not configured so Dagger did not generate a component implementation |
| `Multiple CucumberDaggerComponent factories found` | Two subprojects merged onto one classpath |

---

## "Type X is not provided by any component"

```
java.lang.IllegalStateException: Type com.example.tests.CheckoutSteps is not provided by any component.
```

**Cause.** The generated resolver has no dispatch entry for the type. This happens when:
- The class has no `@Inject`-annotated constructor.
- The class is outside the glue package tree (package doesn't start with the root component's package).
- The type is not a step definition and has no `@Provides` binding.

**Fix.**
1. Add `@Inject` to the constructor.
2. Move the class into the root component's package or a sub-package.
3. For non-step-definition types, add a `@Provides` method in a listed module.

---

## "GeneratedComponentResolver not found"

```
java.lang.IllegalStateException: GeneratedComponentResolver not found.
```

**Cause.** `dev.joss.dagger.cucumber.generated.GeneratedComponentResolver` does not exist on the classpath. The processor generates this class.

**Fix.**
1. Confirm `cucumber-dagger-processor` is an `annotationProcessor` dependency:
   ```kotlin
   testAnnotationProcessor("dev.joss:cucumber-dagger-processor")
   ```
2. Confirm exactly one interface carries `@CucumberDaggerConfiguration`.
3. Run `./gradlew clean test` to force the processor to re-run.

---

## "Only one @CucumberDaggerConfiguration is allowed"

```
error: Only one @CucumberDaggerConfiguration is allowed
```

**Fix.** Remove `@CucumberDaggerConfiguration` from all but one interface. Separate test suites should live in separate Gradle subprojects.

---

## "@CucumberDaggerConfiguration can only be applied to interfaces"

```
error: @CucumberDaggerConfiguration can only be applied to interfaces
```

**Fix.** Convert the annotated type to an interface:

```java
// Incorrect
@CucumberDaggerConfiguration
public class IntegrationTestConfig {}

// Correct
@CucumberDaggerConfiguration
public interface IntegrationTestConfig {}
```

---

## "@Singleton binding ...() cannot be installed in the per-scenario component"

```
error: @Singleton binding providePriceList() cannot be installed in the per-scenario component. Module com.example.ShopModule declares @ScenarioScope bindings, so it is installed there. Move the @Singleton binding to a separate module.
```

**Cause.** A module with any `@ScenarioScope` binding is installed in the per-scenario subcomponent, together with every module it includes. A `@Singleton` (or other custom-scoped) binding in that tree would end up in the subcomponent too, where Dagger rejects it.

**Fix.** Keep scenario-scoped and root-scoped bindings in separate modules, and list both on the root `@Component`:

```java
@Module
public final class ShopModule {
    @Provides @Singleton static PriceList providePriceList() { ... }
}

@Module
public final class ScenarioModule {
    @Provides @ScenarioScope static Basket provideBasket(PriceList priceList) { ... }
}
```

`@Reusable` and unscoped bindings are allowed in a scenario-scoped module.

---

## "Module X is included by scenario-scoped module Y and by root module Z"

**Cause.** The same module is reachable through `@Module(includes = ...)` from a module that is installed in the per-scenario subcomponent and from one that stays on the root component. Dagger cannot install a module in both a component and its subcomponent.

**Fix.** Include the shared module only from the root side, and let the scenario-scoped bindings depend on its bindings (subcomponents can see everything on the root component). Alternatively, split it so each tree includes its own module.

---

## "has neither a static create() nor a static builder() method"

```
java.lang.IllegalStateException: DaggerGeneratedCucumberIntegrationTestConfig
 has neither a static create() nor a static builder() method.
```

**Cause.** The Dagger-generated component class was found on the classpath (otherwise you would see `Could not load component class`), but it has no `static create()` or `static builder()` method. This happens when `dagger-compiler` is not configured as an annotation processor, so Dagger never generated a `DaggerGeneratedCucumber*` implementation — only the interface compiled by `javac` is present.

**Fix.**
1. Confirm both annotation processors are declared:
   ```kotlin
   testAnnotationProcessor("dev.joss:cucumber-dagger-processor")
   testAnnotationProcessor("com.google.dagger:dagger-compiler:<version>")
   ```
2. Run `./gradlew clean test`.

---

## "Multiple CucumberDaggerComponent factories found"

```
java.lang.IllegalStateException: Multiple CucumberDaggerComponent factories found: [...]
```

**Cause.** Two service file entries exist — typically from two subprojects merged onto the same classpath.

**Fix.** Each test suite should have its own Gradle subproject. Only one subproject should run the cucumber-dagger processor.

---

## Enable Dagger compiler errors

If your build fails at runtime with `ClassNotFoundException` or `NoSuchMethodException`, confirm both processors are present:

```kotlin
testAnnotationProcessor("dev.joss:cucumber-dagger-processor")
testAnnotationProcessor("com.google.dagger:dagger-compiler:<version>")
```

Missing `dagger-compiler` turns compile-time graph errors into runtime failures. To see processor output:

```
./gradlew test --info 2>&1 | grep -i "dagger\|cucumber\|error"
```
