# Troubleshooting

## Quick reference

| Error | Likely cause |
|---|---|
| `Type X is not provided by any component` | Missing `@Inject` constructor or wrong package |
| `GeneratedComponentResolver not found` | Processor not configured or `@CucumberDaggerConfiguration` missing |
| `Only one @CucumberDaggerConfiguration is allowed` | Two interfaces annotated |
| `@CucumberDaggerConfiguration can only be applied to interfaces` | Annotation on a class |
| `Binding X.m() is installed on the root component but depends on ..., which is only bound per scenario` | A `@Singleton` binding depends on a `@ScenarioScope` one |
| `Module X mixes @ScenarioScope with other scopes and has instance @Provides methods` | A split module without a constructor the processor can call |
| `cucumber-dagger cannot lay out the modules of X: ... refers to a type that does not exist` | A module includes, or a binding (or an `@Inject` class it depends on) uses, a class that never appears, not even from another annotation processor |
| `@Component.Builder is missing setters for required modules or components: [X]` | A mixed module with constructor arguments has no setter on your own builder |
| `... are re-declared in its package, but Y is not accessible there` | A split module inherits a package-private include or subcomponent from another package |
| `Module X is included by a module that mixes @ScenarioScope with other scopes ... but a scenario module also installs it` | One module needs splitting but a scenario module also includes it |
| `Modules X and Y are both split ... would generate the same delegate module names` | Nested `Outer.Inner` and top-level `Outer_Inner` modules are both split |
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

## "Binding X.m() is installed on the root component but depends on ..., which is only bound per scenario"

```
error: Binding ShopModule.priceList() is installed on the root component but depends on com.example.Basket, which is only bound per scenario (by ShopModule.basket()). Make it @ScenarioScope, or remove the dependency.
```

**Cause.** A binding that lives for the whole test run, such as a `@Singleton`, depends on a `@ScenarioScope` binding. It would outlive the scenario its dependency belongs to. This is reported for modules that mix scopes; elsewhere Dagger reports it as a missing binding.

**Fix.** Make the dependent binding `@ScenarioScope` too (or leave it unscoped, so it moves to the per-scenario side automatically), or inject a root-scoped value instead.

---

## "Module X mixes @ScenarioScope with other scopes and has instance @Provides methods"

```
error: Module com.example.ShopModule mixes @ScenarioScope with other scopes and has instance @Provides methods, so cucumber-dagger creates it itself: once for the root component, and once per scenario for its per-scenario bindings. It must be a non-abstract class with exactly one non-private constructor, or a non-private no-argument constructor; constructor parameters are injected.
```

The same error reads `Module X is split because it is included by a module that mixes scopes, and its module tree has bindings that need the scenario, and has instance @Provides methods ...` for an unscoped module that is split because a mixed module includes it and a binding in its module tree needs a per-scenario binding.

**Cause.** The processor creates a split module itself, so it needs a constructor it can choose unambiguously.

**Fix.** Keep a single non-private constructor, add a non-private no-argument one, or make the `@Provides` methods `static`.

---

## "cucumber-dagger cannot lay out the modules of X: ... refers to a type that does not exist"

**Cause.** Modules are laid out by everything they include and every type their bindings use, including `@Inject` classes and subcomponents those bindings depend on, so the processor waits for types that other annotation processors generate. This one still did not exist when compilation finished. javac usually reports the missing class as well.

**Fix.** Check the class name and that it is on the classpath, or that the annotation processor that generates it is configured.

---

## "@Component.Builder is missing setters for required modules or components: [X]"

**Cause.** Dagger compiles your own `@Component` too, with the mixed module installed whole. A module without a no-argument constructor needs a builder setter there, even though cucumber-dagger creates the module itself.

**Fix.** Add a setter for the module to your `@Component.Builder`, for example `Builder shopModule(ShopModule module);`. The generated builder leaves it out and the runtime never calls it.

---

## "... are re-declared in its package, but Y is not accessible there"

**Cause.** A split module inherits `includes` or `subcomponents` from a `@Module` superclass in another package, and one of them is package-private there. The generated modules live in the split module's package and cannot reference it.

**Fix.** Make that module or subcomponent `public`, or declare it on a module that is not split.

---

## "Module X is included by a module that mixes @ScenarioScope with other scopes ... but a scenario module also installs it"

**Cause.** An unscoped module included by a mixed module has a binding that needs a per-scenario binding, so it would have to be split. A scenario module also includes it, though, so it is already installed in the per-scenario component, and splitting it would bind its keys twice.

**Fix.** Include it from only one of them: usually just the scenario module.

---

## "Modules X and Y are both split ... would generate the same delegate module names"

**Cause.** Generated module names flatten nesting, so a nested `Outer.Inner` and a top-level `Outer_Inner` in the same package map to the same `Outer_Inner_CucumberRootBindings`.

**Fix.** Rename one of the modules.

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
