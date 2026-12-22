# Architecture

## Overview

Three layers work together to wire Dagger into a Cucumber test run:

| Layer | Component | Responsibility |
|---|---|---|
| Compile-time | `cucumber-dagger-processor` | Reads `@CucumberDaggerConfiguration`, emits generated sources |
| Generated code | Dagger compiler | Processes generated sources, produces `Dagger*` impl classes |
| Runtime | `cucumber-dagger` | Implements Cucumber Backend/ObjectFactory SPIs, drives the lifecycle |

## Module structure

| Artefact | Purpose |
|---|---|
| `dev.joss:cucumber-dagger` | Runtime: annotations, `DaggerBackend`, `DaggerObjectFactory`, `ComponentResolver` |
| `dev.joss:cucumber-dagger-processor` | Annotation processor |
| `dev.joss:cucumber-dagger-bom` | Version BOM aligning the two modules above |

## Generated files

The processor emits six artefacts for each `@CucumberDaggerConfiguration` interface:

| File | What it is |
|---|---|
| `GeneratedScopedModule` | `@Module` that includes all user scoped modules |
| `GeneratedScopedComponent` | `@ScenarioScope @Subcomponent` with provision methods for step defs and scoped types |
| `CucumberDaggerModule` | `@Module` declaring the subcomponent and providing the `ScenarioScopedComponent.Builder` binding |
| `GeneratedCucumber{Name}` | `@Component` wrapper extending the user's interface and `CucumberDaggerComponent`; includes `@Component.Builder` when the user declared one |
| `GeneratedComponentResolver` | Implements `ComponentResolver` — type-dispatching without reflection |
| `META-INF/services/…CucumberDaggerComponent` | Service-loader entry pointing to `DaggerGeneratedCucumber{Name}` |

For each user module that mixes `@ScenarioScope` with other scopes, it also emits, in that module's package:

| File | What it is |
|---|---|
| `{Module}_CucumberRootBindings` | `@Module` installed on `GeneratedCucumber{Name}`, delegating to the module's non-`@ScenarioScope` bindings |
| `{Module}_CucumberScenarioBindings` | `@Module` included by `GeneratedScopedModule`, delegating to the module's `@ScenarioScope` bindings (and unscoped bindings that depend on them) |
| `{Module}_CucumberModuleInstance` | Holder for the module instance used by the root-side instance `@Provides` methods, created once for the root component |
| `{Module}_CucumberScenarioModuleInstance` | Holder for the module instance used by the per-scenario instance `@Provides` methods, created once per scenario |

## Component hierarchy

```mermaid
graph TD
    Root["DaggerGeneratedCucumber{Name}<br/>@Singleton — lives for the test run"]
    Sub["GeneratedScopedComponent<br/>@ScenarioScope — created per scenario"]
    Root --> Sub
```

The root component holds all `@Singleton` bindings. The subcomponent inherits them and owns the `@ScenarioScope` bindings. Step definitions are provision methods on the subcomponent and receive both.

## Runtime lifecycle

```mermaid
sequenceDiagram
    participant C as Cucumber
    participant B as DaggerBackend
    participant F as DaggerObjectFactory

    C->>B: loadGlue() [once]
    B->>B: read service file, load DaggerXxx.create()/builder().build()
    B->>B: load GeneratedComponentResolver
    B->>F: configure(component, resolver)

    loop each scenario
        C->>B: buildWorld()
        B->>F: buildWorld()
        F->>F: resolver.createScoped(root) → new subcomponent in ThreadLocal

        C->>F: getInstance(StepClass)
        F->>F: resolver.resolveScoped / resolveRoot

        C->>B: disposeWorld()
        B->>F: disposeWorld()
        F->>F: remove ThreadLocal → subcomponent GC'd
    end
```

The `ThreadLocal` in `DaggerObjectFactory` makes the framework safe for parallel scenario execution.

## Step definition discovery

A class is discovered as a step definition when:
- It has a constructor annotated with `@Inject`
- Its package equals or starts with the root component's package

The processor generates a provision method on `GeneratedScopedComponent` and a dispatch branch in `GeneratedComponentResolver.resolveScoped` for each discovered class.
