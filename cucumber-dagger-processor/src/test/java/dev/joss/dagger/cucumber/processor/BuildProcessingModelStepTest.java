package dev.joss.dagger.cucumber.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import com.palantir.javapoet.ClassName;
import dev.joss.dagger.cucumber.processor.pipeline.StepResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

class BuildProcessingModelStepTest {

  @Test
  void noUserModulesProducesModelWithEmptyCollections() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    ProcessingModel model = captured.get().value();
    assertThat(model.userModules()).isEmpty();
    assertThat(model.userScopedModules()).isEmpty();
    assertThat(model.scopedProvisionMethods()).isEmpty();
    assertThat(model.scopeAnnotations()).isEmpty();
    assertThat(model.rootProvisionMethods()).isEmpty();
  }

  @Test
  void scopeAnnotationOnRootCopiedToModel() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import jakarta.inject.Singleton;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Singleton",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    assertThat(captured.get().value().scopeAnnotations()).hasSize(1);
    assertThat(captured.get().value().scopeAnnotations().getFirst().getAnnotationType().toString())
        .isEqualTo("jakarta.inject.Singleton");
  }

  @Test
  void userModuleWithScenarioScopeMethodAddedToScopedModules() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeModule",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope",
                "  public static SomeService provideSomeService() { return new SomeService(); }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.SomeModule.class})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules()).hasSize(1);
    assertThat(model.userScopedModules().getFirst().getSimpleName().toString())
        .isEqualTo("SomeModule");
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testSomeService");
  }

  @Test
  void namedScenarioScopeMethodIncludesModuleWithoutProvisionMethod() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Named;",
            "  @Provides @ScenarioScope @Named(\"foo\")",
            "  public static SomeService provide() { return new SomeService(); }");

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("SomeModule");
    assertThat(model.scopedProvisionMethods()).isEmpty();
  }

  @Test
  void customQualifiedScenarioScopeMethodIncludesModuleWithoutProvisionMethod() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Qualifier;",
            "  @Qualifier @interface Primary {}",
            "  @Provides @ScenarioScope @Primary",
            "  public static SomeService provide() { return new SomeService(); }");

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("SomeModule");
    assertThat(model.scopedProvisionMethods()).isEmpty();
  }

  @Test
  void qualifiedAndUnqualifiedScenarioScopeMethodsOfSameTypeYieldOneProvisionMethod() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Named;",
            "  @Provides @ScenarioScope @Named(\"foo\")",
            "  public static SomeService provideFoo() { return new SomeService(); }",
            "  @Provides @ScenarioScope",
            "  public static SomeService provide() { return new SomeService(); }");

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testSomeService");
  }

  @Test
  void javaxQualifiedScenarioScopeMethodIncludesModuleWithoutProvisionMethod() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import javax.inject.Named;",
            "  @Provides @ScenarioScope @Named(\"foo\")",
            "  public static SomeService provide() { return new SomeService(); }");

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("SomeModule");
    assertThat(model.scopedProvisionMethods()).isEmpty();
  }

  @Test
  void bindsScenarioScopeMethodsAreScopedAndOnlyUnqualifiedGetProvisionMethod() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.BindsModule.class",
            source("test.Service", "package test;", "public interface Service {}"),
            source(
                "test.ServiceImpl",
                "package test;",
                "public class ServiceImpl implements Service {",
                "  @jakarta.inject.Inject ServiceImpl() {}",
                "}"),
            module(
                "BindsModule",
                "import dagger.Binds;",
                "import jakarta.inject.Named;",
                "@Module",
                "public abstract class BindsModule {",
                "  @Binds @ScenarioScope abstract Service bind(ServiceImpl impl);",
                "  @Binds @ScenarioScope @Named(\"x\") abstract Service bindNamed(ServiceImpl impl);",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("BindsModule");
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testService");
  }

  @Test
  void scenarioScopeMethodInIncludedModuleScopesTheListedModule() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.OuterModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "OuterModule",
                "@Module(includes = InnerModule.class)",
                "public class OuterModule {}"),
            module(
                "InnerModule",
                "import jakarta.inject.Named;",
                "@Module",
                "public class InnerModule {",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "  @Provides @ScenarioScope @Named(\"x\")",
                "  static SomeService provideNamed() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("OuterModule");
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testSomeService");
  }

  @Test
  void reusableAndUnscopedBindingsAreAllowedInScenarioScopedModule() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import dagger.Reusable;",
            "  @Provides @ScenarioScope",
            "  public static SomeService provide() { return new SomeService(); }",
            "  @Provides @Reusable",
            "  public static String provideName() { return \"name\"; }",
            "  @Provides",
            "  public static Integer provideCount() { return 1; }");

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
  }

  @Test
  void unscopedModuleSharedByRootAndScenarioScopedTreesIsAllowed() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ScopedModule.class, test.RootModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "ScopedModule",
                "@Module(includes = SharedModule.class)",
                "public class ScopedModule {",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "RootModule",
                "@Module(includes = SharedModule.class)",
                "public class RootModule {}"),
            module(
                "SharedModule",
                "import dagger.Reusable;",
                "@Module",
                "public class SharedModule {",
                "  @Provides static String provideName() { return \"name\"; }",
                "  @Provides @Reusable static Integer provideCount() { return 1; }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().value().userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("ScopedModule");
  }

  @Test
  void scenarioScopeMethodInModuleIncludedBySuperclassScopesTheListedModule() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ChildModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module("ChildModule", "@Module", "public class ChildModule extends BaseModule {}"),
            module(
                "BaseModule",
                "@Module(includes = InnerModule.class)",
                "public abstract class BaseModule {}"),
            module(
                "InnerModule",
                "import jakarta.inject.Named;",
                "@Module",
                "public class InnerModule {",
                "  @Provides @ScenarioScope @Named(\"x\")",
                "  static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("ChildModule");
    assertThat(model.scopedProvisionMethods()).isEmpty();
  }

  @Test
  void scenarioScopeMethodInheritedFromSuperclassScopesTheListedModule() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ChildModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module("ChildModule", "@Module", "public class ChildModule extends BaseModule {}"),
            module(
                "BaseModule",
                "@Module",
                "public abstract class BaseModule {",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("ChildModule");
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testSomeService");
  }

  @Test
  void scenarioScopeMethodInheritedFromGenericSuperclassUsesSpecialisedReturnType() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ChildModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "BaseModule",
                "@Module",
                "public abstract class BaseModule<T> {",
                "  @Provides @ScenarioScope T provide() { return create(); }",
                "  abstract T create();",
                "}"),
            module(
                "ChildModule",
                "@Module",
                "public class ChildModule extends BaseModule<SomeService> {",
                "  @Override SomeService create() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("ChildModule");
    assertThat(model.scopedProvisionMethods())
        .containsExactly(entry(ClassName.get("test", "SomeService"), "testSomeService"));
  }

  @Test
  void bindsScenarioScopeMethodInheritedFromInterfaceScopesTheListedModule() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.BindsModule.class",
            source("test.Service", "package test;", "public interface Service {}"),
            source(
                "test.ServiceImpl",
                "package test;",
                "public class ServiceImpl implements Service {",
                "  @jakarta.inject.Inject ServiceImpl() {}",
                "}"),
            module(
                "BindsContract",
                "import dagger.Binds;",
                "@Module",
                "public interface BindsContract {",
                "  @Binds @ScenarioScope Service bind(ServiceImpl impl);",
                "}"),
            module(
                "BindsModule",
                "@Module",
                "public abstract class BindsModule implements BindsContract {}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("BindsModule");
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testService");
  }

  @Test
  void inaccessiblePackagePrivateSuperclassBindingIsIgnored() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ChildModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.base.BaseModule",
                "package test.base;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class BaseModule {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "}"),
            module(
                "ChildModule",
                "@Module",
                "public class ChildModule extends test.base.BaseModule {",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    assertThat(captured.get().value().scopedProvisionMethods().values())
        .containsExactly("testSomeService");
  }

  @Test
  void moduleMixingSingletonAndScenarioScopeIsSplit() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton;",
            "  @Provides @ScenarioScope",
            "  public static SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton",
            "  public static String provideName() { return \"name\"; }");

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules()).isEmpty();
    SplitModule split = split(model, "SomeModule");
    assertThat(names(split.rootMethods())).containsExactly("provideName");
    assertThat(names(split.scenarioMethods())).containsExactly("provide");
    assertThat(split.rootInstance()).isFalse();
    assertThat(split.scenarioInstance()).isFalse();
    assertThat(model.scopedProvisionMethods().values()).containsExactly("testSomeService");
  }

  @Test
  void singletonInIncludedModuleSplitsTheIncludingModuleAndKeepsTheIncludedOneOnRoot() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.OuterModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "OuterModule",
                "@Module(includes = InnerModule.class)",
                "public class OuterModule {",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "InnerModule",
                "import javax.inject.Singleton;",
                "@Module",
                "public class InnerModule {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    SplitModule split = split(model, "OuterModule");
    assertThat(split.rootMethods()).isEmpty();
    assertThat(names(split.scenarioMethods())).containsExactly("provide");
    assertThat(split.rootIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("InnerModule");
  }

  @Test
  void singletonModuleSharedByRootAndSplitModuleIsInstalledOnceOnRoot() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ScopedModule.class, test.RootModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "ScopedModule",
                "@Module(includes = SharedModule.class)",
                "public class ScopedModule {",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "RootModule",
                "@Module(includes = SharedModule.class)",
                "public class RootModule {}"),
            module(
                "SharedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SharedModule {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.splitModules())
        .extracting(m -> m.module().getSimpleName().toString())
        .containsExactly("ScopedModule");
    assertThat(split(model, "ScopedModule").rootIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("SharedModule");
    assertThat(model.userScopedModules()).isEmpty();
  }

  @Test
  void nestedMixedModulesAreSplitIndividually() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.OuterModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "OuterModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = {InnerModule.class, ScenarioOnlyModule.class})",
                "public class OuterModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "}"),
            module(
                "InnerModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class InnerModule {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "  @Provides @ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "ScenarioOnlyModule",
                "@Module",
                "public class ScenarioOnlyModule {",
                "  @Provides @ScenarioScope static Long provideLong() { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.splitModules())
        .extracting(m -> m.module().getSimpleName().toString())
        .containsExactly("OuterModule", "InnerModule");
    assertThat(names(split(model, "OuterModule").rootMethods())).containsExactly("provideCount");
    assertThat(names(split(model, "InnerModule").scenarioMethods())).containsExactly("provide");
    // Included modules hang off the generated halves of the module that includes them.
    SplitModule outer = split(model, "OuterModule");
    assertThat(outer.listed()).isTrue();
    assertThat(split(model, "InnerModule").listed()).isFalse();
    assertThat(outer.scenarioIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("ScenarioOnlyModule");
    assertThat(outer.splitIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("InnerModule");
    assertThat(model.userScopedModules()).isEmpty();
    assertThat(model.scopedProvisionMethods().values())
        .containsExactlyInAnyOrder("testSomeService", "javaLangLong");
  }

  @Test
  void unscopedBindingsDependingOnScenarioBindingsMoveToScenarioSide() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Provider; import jakarta.inject.Singleton;",
            "  @Provides @ScenarioScope",
            "  public static SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton public static String provideName() { return \"name\"; }",
            "  @Provides public static Integer provideCount(Provider<SomeService> s) { return 1; }",
            "  @Provides public static Long provideBig(Integer count) { return 1L; }",
            "  @Provides public static Short provideSmall(String name) { return 1; }");

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.rootMethods())).containsExactly("provideName", "provideSmall");
    assertThat(names(split.scenarioMethods()))
        .containsExactly("provide", "provideCount", "provideBig");
  }

  @Test
  void rootBindingDependingOnScenarioBindingHaltsAndEmitsError() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton;",
            "  @Provides @ScenarioScope",
            "  public static SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton",
            "  public static String provideName(SomeService s) { return \"name\"; }");

    assertThat(compilation)
        .hadErrorContaining(
            "Binding SomeModule.provideName() is installed on the root component but depends on"
                + " test.SomeService, which is only bound per scenario (by SomeModule.provide())");
    assertThat(captured.get().isFailed()).isTrue();
  }

  @Test
  void splitModuleWithInstanceProvidesUsesItsConstructor() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Named; import jakarta.inject.Singleton;",
            "  private final String prefix;",
            "  SomeModule(@Named(\"prefix\") String prefix) { this.prefix = prefix; }",
            "  @Provides @ScenarioScope SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton static Integer provideCount() { return 1; }");

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    // Only the per-scenario binding is an instance method, so only that side gets an instance.
    assertThat(split.rootInstance()).isFalse();
    assertThat(split.scenarioInstance()).isTrue();
    assertThat(split.constructor().getParameters()).hasSize(1);
  }

  @Test
  void splitModuleWithInstanceProvidesAndSeveralConstructorsHaltsAndEmitsError() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton;",
            "  SomeModule(Long id) {}",
            "  SomeModule(String name) {}",
            "  @Provides @ScenarioScope SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton static Integer provideCount() { return 1; }");

    assertThat(compilation)
        .hadErrorContaining(
            "Module test.SomeModule mixes @ScenarioScope with other scopes and has instance"
                + " @Provides methods");
    assertThat(captured.get().isFailed()).isTrue();
  }

  @Test
  void scenarioScopedMultibindingContributionGetsNoProvisionMethod() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import dagger.multibindings.IntoSet;",
            "  @Provides @IntoSet @ScenarioScope",
            "  public static SomeService provide() { return new SomeService(); }");

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(model.userScopedModules())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("SomeModule");
    assertThat(model.scopedProvisionMethods()).isEmpty();
  }

  @Test
  void moduleOnlyReachableFromScenarioModuleCountsAsScenarioOnlyForPlacement() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class, test.ScenarioModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideConsumer(String helper) { return 1L; }",
                "}"),
            module(
                "ScenarioModule",
                "@Module(includes = HelperModule.class)",
                "public class ScenarioModule {",
                "  @Provides @ScenarioScope static Short provideShort() { return 1; }",
                "}"),
            module(
                "HelperModule",
                "@Module",
                "public class HelperModule {",
                "  @Provides static String provideHelper() { return \"helper\"; }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "MixedModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provide", "provideConsumer");
    assertThat(names(split.rootMethods())).containsExactly("provideCount");
  }

  @Test
  void consumersMoveOnlyForCollectionsWithNoRootSideAvailability() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import dagger.multibindings.*; import jakarta.inject.*; import java.util.*;",
            "  @Provides @IntoSet @ScenarioScope static String provideTag() { return \"t\"; }",
            "  @Provides @IntoSet @Singleton static String provideRootTag() { return \"r\"; }",
            "  @Provides static Long provideJoined(Set<String> tags) { return 1L; }",
            "  @Provides @Singleton static Short provideRootSize(Set<String> tags) { return 1; }",
            "  @Provides @IntoMap @StringKey(\"a\") @ScenarioScope",
            "  static Double provideEntry() { return 1.0; }",
            "  @Provides static Character provideMapUser(Map<String, Provider<Double>> m) {",
            "    return 'c';",
            "  }");

    // Set<String> has a root contribution, so its consumers stay on the root (Dagger re-resolves
    // an unscoped consumer per scenario). The map exists only per scenario, so its consumer moves.
    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.rootMethods()))
        .containsExactly("provideRootTag", "provideJoined", "provideRootSize");
    assertThat(names(split.scenarioMethods()))
        .containsExactly("provideTag", "provideEntry", "provideMapUser");
  }

  @Test
  void consumerOfCollectionDeclaredOnlyPerScenarioMoves() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "import java.util.Set;",
                "@Module(includes = ScenarioOnlyModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides static Long provideConsumer(Set<String> strings) { return 1L; }",
                "}"),
            module(
                "ScenarioOnlyModule",
                "import dagger.multibindings.Multibinds;",
                "import java.util.Set;",
                "@Module",
                "public abstract class ScenarioOnlyModule {",
                "  @Multibinds abstract Set<String> strings();",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "MixedModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provideConsumer");
  }

  @Test
  void dependenciesThroughInjectConstructorsAndMembersAreFollowed() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.SomeModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Helper",
                "package test;",
                "public class Helper {",
                "  @jakarta.inject.Inject Helper(SomeService service) {}",
                "}"),
            source(
                "test.FieldHelper",
                "package test;",
                "public class FieldHelper {",
                "  @jakarta.inject.Inject SomeService service;",
                "  @jakarta.inject.Inject FieldHelper() {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideReceipt(Helper helper) { return 1L; }",
                "  @Provides static Short provideOther(FieldHelper helper) { return 1; }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.scenarioMethods()))
        .containsExactly("provide", "provideReceipt", "provideOther");
  }

  @Test
  void rootSingletonDependingOnScenarioBindingThroughInjectClassHaltsAndEmitsError() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.SomeModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Helper",
                "package test;",
                "public class Helper {",
                "  @jakarta.inject.Inject Helper(SomeService service) {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Integer provideCount(Helper helper) { return 1; }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "Binding SomeModule.provideCount() is installed on the root component but depends on"
                + " test.Helper, which is only bound per scenario (by SomeModule.provide())");
  }

  @Test
  void qualifiersAreComparedByValueIncludingDefaults() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Named; import jakarta.inject.Singleton;",
            "  @Provides @Singleton static Integer provideCount() { return 1; }",
            "  @Provides @ScenarioScope @Named",
            "  static SomeService provide() { return new SomeService(); }",
            "  @Provides static Long provideUser(@Named(\"\") SomeService service) { return 1L; }");

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provide", "provideUser");
  }

  @Test
  void explicitlyBoundOptionalIsNotUnwrapped() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton; import java.util.Optional;",
            "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton static Optional<SomeService> provideOptional() {",
            "    return Optional.empty();",
            "  }",
            "  @Provides @Singleton static Integer provideUser(Optional<SomeService> service) {",
            "    return 1;",
            "  }");

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.rootMethods())).containsExactly("provideOptional", "provideUser");
  }

  @Test
  void builderBoundInstanceTakesPrecedenceOverInjectConstructor() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              TypeElement builder =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent.Builder");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), builder);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Helper",
                "package test;",
                "public class Helper {",
                "  @jakarta.inject.Inject Helper(SomeService service) {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Integer provideCount(Helper helper) { return 1; }",
                "}"),
            source(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.SomeModule.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder {",
                "    @BindsInstance Builder helper(Helper helper);",
                "    AppComponent build();",
                "  }",
                "}"));

    // Helper is bound by the builder, so its @Inject constructor (needing a scenario binding)
    // is never used and the singleton consuming it is valid.
    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
  }

  @Test
  void genericMethodInheritedByTwoSplitModulesIsPlacedPerModule() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ModuleA.class, test.ModuleB.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "Base",
                "import java.util.List;",
                "@Module",
                "public abstract class Base<T> {",
                "  @Provides List<T> provideList(T value) { return List.of(value); }",
                "}"),
            module(
                "ModuleA",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class ModuleA extends Base<SomeService> {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "ModuleB",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class ModuleB extends Base<String> {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "  @Provides @ScenarioScope static Short provideShort() { return 1; }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(names(split(model, "ModuleA").scenarioMethods())).contains("provideList");
    assertThat(names(split(model, "ModuleB").rootMethods())).contains("provideList");
  }

  @Test
  void injectedMembersOfSuperclassesInOtherPackagesAreFollowed() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.SomeModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.base.BaseHelper",
                "package test.base;",
                "public class BaseHelper {",
                "  @jakarta.inject.Inject test.SomeService service;",
                "}"),
            source(
                "test.Helper",
                "package test;",
                "public class Helper extends test.base.BaseHelper {",
                "  @jakarta.inject.Inject Helper() {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideReceipt(Helper helper) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provide", "provideReceipt");
  }

  @Test
  void rootOptionalDeclarationKeepsSingletonConsumerValid() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.SomeModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "SomeModule",
                "import dagger.BindsOptionalOf; import jakarta.inject.Singleton; import java.util.*;",
                "@Module",
                "public abstract class SomeModule {",
                "  @BindsOptionalOf abstract SomeService optionalService();",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Integer provideUser(Optional<SomeService> service) {",
                "    return 1;",
                "  }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.rootMethods())).contains("provideUser");
  }

  @Test
  void explicitProviderMapIsDistinctFromScenarioPlainMap() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Provider; import jakarta.inject.Singleton; import java.util.*;",
            "  @Provides @Singleton static Map<String, Provider<Double>> provideProviderMap() {",
            "    return Map.of();",
            "  }",
            "  @Provides @ScenarioScope static Map<String, Double> providePlainMap() {",
            "    return Map.of();",
            "  }",
            "  @Provides @Singleton",
            "  static Integer provideUser(Map<String, Provider<Double>> map) { return 1; }");

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
  }

  @Test
  void builderSetterInheritedFromGenericInterfaceIsResolved() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              TypeElement builder =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent.Builder");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), builder);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Helper",
                "package test;",
                "public class Helper {",
                "  @jakarta.inject.Inject Helper(SomeService service) {}",
                "}"),
            source(
                "test.BaseBuilder",
                "package test;",
                "public interface BaseBuilder<T, B> {",
                "  @dagger.BindsInstance B value(T value);",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Integer provideCount(Helper helper) { return 1; }",
                "}"),
            source(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.SomeModule.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder extends BaseBuilder<Helper, Builder> {",
                "    AppComponent build();",
                "  }",
                "}"));

    // The inherited setter binds Helper (not T), so the singleton's Helper is the bound instance.
    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
  }

  @Test
  void optionalProviderFormsMatchScenarioOnlyOptionalDeclaration() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Provider; import jakarta.inject.Singleton;",
                "import java.util.Optional;",
                "@Module(includes = ScenarioOnlyModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides static Character provideUser(Optional<Provider<Long>> value) {",
                "    return 'c';",
                "  }",
                "}"),
            module(
                "ScenarioOnlyModule",
                "import dagger.BindsOptionalOf;",
                "@Module",
                "public abstract class ScenarioOnlyModule {",
                "  @BindsOptionalOf abstract Long optionalLong();",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "MixedModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provideUser");
  }

  @Test
  void rootModuleIncludedBySplitModuleIsSplitWhenItsBindingsNeedTheScenario() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = ReceiptModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "ReceiptModule",
                "@Module",
                "public class ReceiptModule {",
                "  @Provides static Long provideReceipt(SomeService service) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    SplitModule mixed = split(model, "MixedModule");
    assertThat(mixed.rootIncludes()).isEmpty();
    assertThat(mixed.splitIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("ReceiptModule");
    SplitModule receipt = split(model, "ReceiptModule");
    assertThat(receipt.listed()).isFalse();
    assertThat(names(receipt.scenarioMethods())).containsExactly("provideReceipt");
  }

  @Test
  void rootModuleNeedingTheScenarioThatAScenarioModuleAlsoInstallsIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class, test.ScenarioModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = ReceiptModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "ScenarioModule",
                "@Module(includes = ReceiptModule.class)",
                "public class ScenarioModule {",
                "  @Provides @ScenarioScope static Short provideShort() { return 1; }",
                "}"),
            module(
                "ReceiptModule",
                "@Module",
                "public class ReceiptModule {",
                "  @Provides static Long provideReceipt(SomeService service) { return 1L; }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "Module test.ReceiptModule is included by a module that mixes @ScenarioScope with"
                + " other scopes, and its binding provideReceipt() needs a per-scenario binding,"
                + " but a scenario module also installs it");
  }

  @Test
  void unresolvedIncludeOfSplitModuleIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = NotGeneratedYet.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "cucumber-dagger cannot lay out the modules of test.AppComponent: the @Module or"
                + " @Component annotation of test.MixedModule refers to a type that does not"
                + " exist");
  }

  @Test
  void unresolvedTypeArgumentOfModuleSuperclassIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Base",
                "package test;",
                "public abstract class Base<T> {",
                "  @dagger.Provides @jakarta.inject.Singleton T provideT() { return null; }",
                "}"),
            module(
                "MixedModule",
                "@Module",
                "public class MixedModule extends Base<NotGeneratedYet> {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "cucumber-dagger cannot lay out the modules of test.AppComponent: the superclass of"
                + " test.MixedModule refers to a type that does not exist");
  }

  @Test
  void injectCyclesDoNotCacheProvisionalAnswers() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.SomeModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.A",
                "package test;",
                "public class A {",
                "  @jakarta.inject.Inject A(jakarta.inject.Provider<B> b, SomeService service) {}",
                "}"),
            source(
                "test.B",
                "package test;",
                "public class B {",
                "  @jakarta.inject.Inject B(A a) {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideFromA(A a) { return 1L; }",
                "  @Provides static Short provideFromB(B b) { return 1; }",
                "}"));

    // Evaluating A first visits B while A is in progress; B must not be cached as root-safe.
    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(names(split.scenarioMethods()))
        .containsExactly("provide", "provideFromA", "provideFromB");
  }

  @Test
  void injectCyclesDoNotHideRootToScenarioErrors() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.SomeModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.A",
                "package test;",
                "public class A {",
                "  @jakarta.inject.Inject A(jakarta.inject.Provider<B> b, SomeService service) {}",
                "}"),
            source(
                "test.B",
                "package test;",
                "public class B {",
                "  @jakarta.inject.Inject B(A a) {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Long provideFromA(A a) { return 1L; }",
                "  @Provides @Singleton static Short provideFromB(B b) { return 1; }",
                "}"));

    // Checking provideFromA visits B while A is in progress; B's provisional "root-safe" answer
    // must not be cached, or provideFromB's error would be missed.
    assertThat(compilation)
        .hadErrorContaining(
            "Binding SomeModule.provideFromB() is installed on the root component but depends on"
                + " test.B");
  }

  @Test
  void bindsInstanceOnBuilderSetterParameterIsAnExplicitBinding() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              TypeElement builder =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent.Builder");
              captured.set(
                  new BuildProcessingModelStep()
                      .execute(
                          ctx,
                          new CollectedStepDefs(root, "test", new LinkedHashMap<>(), builder)));
            },
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Helper",
                "package test;",
                "public class Helper {",
                "  @jakarta.inject.Inject Helper(SomeService service) {}",
                "}"),
            module(
                "SomeModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Integer provideCount(Helper helper) { return 1; }",
                "}"),
            source(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.SomeModule.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder {",
                "    Builder helper(@BindsInstance Helper helper);",
                "    AppComponent build();",
                "  }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
  }

  @Test
  void rawOptionalDependencyDoesNotCrash() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton;",
            "  @Provides @Singleton static Integer provideCount() { return 1; }",
            "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
            "  @SuppressWarnings(\"rawtypes\")",
            "  @Provides static Long provideUser(java.util.Optional value) { return 1L; }");

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
  }

  @Test
  void scenarioOnlyOptionalDeclarationIsNamedInTheDependencyError() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton; import java.util.Optional;",
                "@Module(includes = ScenarioOnlyModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount(Optional<Long> value) {",
                "    return 1;",
                "  }",
                "}"),
            module(
                "ScenarioOnlyModule",
                "import dagger.BindsOptionalOf;",
                "@Module",
                "public abstract class ScenarioOnlyModule {",
                "  @BindsOptionalOf abstract Long optionalLong();",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).hadErrorContaining("(by ScenarioOnlyModule.optionalLong())");
  }

  @Test
  void nestedRootModuleNeedingTheScenarioIsSplitWithItsIncludePath() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = MiddleModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "MiddleModule",
                "@Module(includes = LinesModule.class)",
                "public class MiddleModule {}"),
            module(
                "LinesModule",
                "@Module",
                "public class LinesModule {",
                "  @Provides static Long provideLines(SomeService service) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    ProcessingModel model = captured.get().value();
    assertThat(split(model, "MixedModule").splitIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("MiddleModule");
    assertThat(split(model, "MiddleModule").splitIncludes())
        .extracting(m -> m.getSimpleName().toString())
        .containsExactly("LinesModule");
    assertThat(names(split(model, "LinesModule").scenarioMethods()))
        .containsExactly("provideLines");
  }

  @Test
  void everyModuleOnAnIncludePathToASplitRootModuleIsSplit() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = {YModule.class, LinesModule.class})",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module("YModule", "@Module(includes = XModule.class)", "public class YModule {}"),
            module("XModule", "@Module(includes = LinesModule.class)", "public class XModule {}"),
            module(
                "LinesModule",
                "@Module",
                "public class LinesModule {",
                "  @Provides static Long provideLines(SomeService service) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().value().splitModules())
        .extracting(m -> m.module().getSimpleName().toString())
        .containsExactlyInAnyOrder("MixedModule", "YModule", "XModule", "LinesModule");
    for (SplitModule split : captured.get().value().splitModules()) {
      assertThat(split.rootIncludes()).isEmpty();
    }
  }

  @Test
  void inaccessibleIncludeInheritedFromAnotherPackageIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.base.Helpers",
                "package test.base;",
                "@dagger.Module",
                "class Helpers {",
                "  @dagger.Provides static Long provideLong() { return 1L; }",
                "}"),
            source(
                "test.base.Base",
                "package test.base;",
                "@dagger.Module(includes = Helpers.class)",
                "public abstract class Base {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule extends test.base.Base {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "so the includes it inherits from test.base.Base are re-declared in its package, but"
                + " test.base.Helpers is not accessible there");
  }

  @Test
  void unresolvedIncludeOfPromotedRootModuleIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = LinesModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "LinesModule",
                "@Module(includes = NotGeneratedYet.class)",
                "public class LinesModule {",
                "  @Provides static Long provideLines(SomeService service) { return 1L; }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "cucumber-dagger cannot lay out the modules of test.AppComponent: the @Module or"
                + " @Component annotation of test.LinesModule refers to a type that does not"
                + " exist");
  }

  @Test
  void rootSingletonConsumingACollectionContributedOnlyPerScenarioIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import dagger.multibindings.IntoSet; import jakarta.inject.Singleton;"
                + " import java.util.Set;",
            "  @Provides @IntoSet @ScenarioScope static String provideTag() { return \"t\"; }",
            "  @Provides @Singleton static Integer provideCount(Set<String> tags) { return 1; }");

    assertThat(compilation)
        .hadErrorContaining(
            "Binding SomeModule.provideCount() is installed on the root component but depends on"
                + " java.util.Set<java.lang.String>, which is only bound per scenario");
  }

  @Test
  void providerBrokenInjectCyclesArePlacedInLinearTime() {
    // Each of N @Inject classes depends on every other through Provider. Re-walking every simple
    // path is exponential: N = 11 took a minute, N = 13 effectively hangs.
    int n = 14;
    List<JavaFileObject> sources = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      StringBuilder parameters = new StringBuilder();
      for (int j = 0; j < n; j++) {
        if (j == i) continue;
        if (parameters.length() > 0) parameters.append(", ");
        parameters.append("jakarta.inject.Provider<C").append(j).append("> p").append(j);
      }
      sources.add(
          source(
              "test.C" + i,
              "package test;",
              "public class C" + i + " {",
              "  @jakarta.inject.Inject C" + i + "(" + parameters + ") {}",
              "}"));
    }
    sources.add(source("test.SomeService", "package test;", "public class SomeService {}"));
    sources.add(
        module(
            "MixedModule",
            "import jakarta.inject.Singleton;",
            "@Module",
            "public class MixedModule {",
            "  @Provides @Singleton static Integer provideCount() { return 1; }",
            "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
            "  @Provides static Long provideLong(C0 c) { return 1L; }",
            "}"));
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
            java.time.Duration.ofSeconds(30),
            () ->
                compileModel(
                    captured, "test.MixedModule.class", sources.toArray(JavaFileObject[]::new)));

    assertThat(compilation).succeeded();
    assertThat(names(split(captured.get().value(), "MixedModule").rootMethods()))
        .containsExactly("provideCount", "provideLong");
  }

  @Test
  void bindingDependingOnAnAssistedFactoryForAPerScenarioTypeMovesToTheScenarioSide() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Foo",
                "package test;",
                "import dagger.assisted.Assisted;",
                "import dagger.assisted.AssistedInject;",
                "public class Foo {",
                "  @AssistedInject Foo(SomeService service, @Assisted String name) {}",
                "}"),
            source(
                "test.FooFactory",
                "package test;",
                "@dagger.assisted.AssistedFactory",
                "public interface FooFactory { Foo create(String name); }"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideLong(FooFactory factory) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "MixedModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provide", "provideLong");
  }

  @Test
  void bindingDependingOnAMembersInjectorForAPerScenarioMemberMovesToTheScenarioSide() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Target",
                "package test;",
                "public class Target { @jakarta.inject.Inject SomeService service; }"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideLong(dagger.MembersInjector<Target> injector) {",
                "    return 1L;",
                "  }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "MixedModule");
    assertThat(names(split.scenarioMethods())).containsExactly("provide", "provideLong");
  }

  @Test
  void subcomponentThatNeedsPerScenarioBindingsIsDeclaredOnTheScenarioSide() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Child",
                "package test;",
                "@dagger.Subcomponent",
                "public interface Child {",
                "  SomeService service();",
                "  @dagger.Subcomponent.Builder interface Builder { Child build(); }",
                "}"),
            source(
                "test.Other",
                "package test;",
                "@dagger.Subcomponent",
                "public interface Other {",
                "  Integer count();",
                "  @dagger.Subcomponent.Builder interface Builder { Other build(); }",
                "}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(subcomponents = {Child.class, Other.class})",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideLong(Child.Builder builder) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "MixedModule");
    assertThat(split.scenarioSubcomponents().stream().map(Object::toString))
        .containsExactly("test.Child");
    assertThat(split.rootSubcomponents().stream().map(Object::toString))
        .containsExactly("test.Other");
    // Child.Builder is only bound per scenario now, so its consumer follows it.
    assertThat(names(split.scenarioMethods())).containsExactly("provide", "provideLong");
  }

  @Test
  void rootSingletonDependingOnAPerScenarioSubcomponentNamesTheSubcomponent() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Child",
                "package test;",
                "@dagger.Subcomponent",
                "public interface Child {",
                "  SomeService service();",
                "  @dagger.Subcomponent.Builder interface Builder { Child build(); }",
                "}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(subcomponents = Child.class)",
                "public class MixedModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides @Singleton static Long provideLong(Child.Builder builder) { return 1L; }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "which is only bound per scenario (by the subcomponent test.Child, which needs"
                + " per-scenario bindings)");
  }

  @Test
  void everyDistinctRootScopeIsCollected() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "@Module(includes = LegacyModule.class)",
                "public class MixedModule {",
                "  @Provides @jakarta.inject.Singleton static String provideName() { return \"\"; }",
                "  @Provides @jakarta.inject.Singleton static Long provideLong() { return 1L; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "LegacyModule",
                "@Module",
                "public class LegacyModule {",
                "  @Provides @javax.inject.Singleton static Integer provideCount() { return 1; }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(
            captured.get().value().splitRootScopes().stream()
                .map(scope -> scope.getAnnotationType().toString()))
        .containsExactly("jakarta.inject.Singleton", "javax.inject.Singleton");
  }

  @Test
  void modulesOnlyInstalledPerScenarioAreNotOnTheRoot() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class, test.RootModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = {ScenarioModule.class, HelperModule.class})",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "}"),
            module(
                "ScenarioModule",
                "@Module(includes = ScenarioHelper.class)",
                "public class ScenarioModule {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "ScenarioHelper",
                "@Module",
                "public class ScenarioHelper {",
                "  @Provides static Long provideLong() { return 1L; }",
                "}"),
            module(
                "HelperModule",
                "@Module",
                "public class HelperModule {",
                "  @Provides static String provideName() { return \"\"; }",
                "}"),
            module(
                "RootModule",
                "@Module",
                "public class RootModule {",
                "  @Provides static Character provideChar() { return 'c'; }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(
            captured.get().value().modulesNotOnRoot().stream()
                .map(m -> m.getSimpleName().toString()))
        .containsExactly("MixedModule", "ScenarioModule", "ScenarioHelper");
  }

  @Test
  void collectionOnlyContributedPerScenarioIsReportedWithItsContributor() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import dagger.multibindings.IntoSet; import jakarta.inject.Singleton;"
                + " import java.util.Set;",
            "  @Provides @IntoSet @ScenarioScope static String provideTag() { return \"t\"; }",
            "  @Provides @Singleton static Integer provideCount(Set<String> tags) { return 1; }");

    assertThat(compilation)
        .hadErrorContaining(
            "depends on java.util.Set<java.lang.String>, which is only bound per scenario (by"
                + " SomeModule.provideTag())");
  }

  @Test
  void qualifierOnABindsInstanceSetterMethodIsIgnoredLikeDagger() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              TypeElement builder =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent.Builder");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), builder);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Config",
                "package test;",
                "public class Config { @jakarta.inject.Inject Config(SomeService s) {} }"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideLong(Config config) { return 1L; }",
                "}"),
            source(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "import jakarta.inject.Named;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = MixedModule.class)",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder {",
                "    @BindsInstance @Named(\"x\") Builder config(Config config);",
                "    AppComponent build();",
                "  }",
                "}"));

    assertThat(compilation).succeeded();
    // Dagger binds plain Config from the builder, so provideLong needs nothing per scenario.
    assertThat(names(split(captured.get().value(), "MixedModule").rootMethods()))
        .containsExactly("provideCount", "provideLong");
  }

  @Test
  void splitModuleWithSeveralConstructorsUsesItsNoArgumentConstructor() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton;",
            "  SomeModule() {}",
            "  SomeModule(String name) {}",
            "  @Provides @ScenarioScope SomeService provide() { return new SomeService(); }",
            "  @Provides @Singleton Integer provideCount() { return 1; }");

    assertThat(compilation).succeeded();
    SplitModule split = split(captured.get().value(), "SomeModule");
    assertThat(split.constructor().getParameters()).isEmpty();
    assertThat(split.rootInstance()).isTrue();
    assertThat(split.scenarioInstance()).isTrue();
  }

  @Test
  void pathModuleWithoutAUsableConstructorGetsAnAccurateError() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = PathModule.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "PathModule",
                "@Module(includes = NeedingModule.class)",
                "public class PathModule {",
                "  PathModule(String a) {}",
                "  PathModule(Long b) {}",
                "  @Provides Character provideChar() { return 'c'; }",
                "}"),
            module(
                "NeedingModule",
                "@Module",
                "public class NeedingModule {",
                "  @Provides static Double provideDouble(SomeService service) { return 1.0; }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "Module test.PathModule is split because it is included by a module that mixes"
                + " scopes, and its module tree has bindings that need the scenario");
  }

  @Test
  void scopedRootIncludeNeedingTheScenarioIsReportedWithoutBeingSplit() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module(includes = RootOnly.class)",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"),
            module(
                "RootOnly",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class RootOnly {",
                "  RootOnly(String a) {}",
                "  RootOnly(Long b) {}",
                "  @Provides @Singleton Double provideDouble(SomeService service) { return 1.0; }",
                "}"));

    // Only the real problem is reported: RootOnly is not split, so its constructors do not matter.
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining(
            "Binding RootOnly.provideDouble() is installed on the root component but depends on"
                + " test.SomeService");
  }

  @Test
  void bindingSignatureWithAnUnresolvedTypeIsReported() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileWithScopedModule(
            captured,
            "import jakarta.inject.Singleton;",
            "  @Provides @Singleton static NotGeneratedYet provideGen() { return null; }",
            "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }");

    assertThat(compilation)
        .hadErrorContaining(
            "cucumber-dagger cannot lay out the modules of test.AppComponent: method"
                + " test.SomeModule.provideGen() refers to a type that does not exist");
    assertThat(captured.get().isFailed()).isTrue();
  }

  @Test
  void bindingNeedingTheCreatorOfASubcomponentDeclaredByAScenarioModuleMoves() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ScenarioModule.class, test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            source(
                "test.Child",
                "package test;",
                "@dagger.Subcomponent",
                "public interface Child {",
                "  @dagger.Subcomponent.Builder interface Builder { Child build(); }",
                "}"),
            module(
                "ScenarioModule",
                "@Module(subcomponents = Child.class)",
                "public class ScenarioModule {",
                "  @Provides @ScenarioScope static Double provideDouble() { return 1.0; }",
                "}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideLong(Child.Builder builder) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(names(split(captured.get().value(), "MixedModule").scenarioMethods()))
        .containsExactly("provide", "provideLong");
  }

  @Test
  void guavaOptionalOfAPerScenarioOptionalDeclarationMoves() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        compileModel(
            captured,
            "test.ScenarioModule.class, test.MixedModule.class",
            source("test.SomeService", "package test;", "public class SomeService {}"),
            module(
                "ScenarioModule",
                "@Module",
                "public abstract class ScenarioModule {",
                "  @dagger.BindsOptionalOf abstract Character optionalChar();",
                "  @Provides @ScenarioScope static Double provideDouble() { return 1.0; }",
                "}"),
            module(
                "MixedModule",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class MixedModule {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long provideLong(",
                "      com.google.common.base.Optional<Character> c) { return 1L; }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(names(split(captured.get().value(), "MixedModule").scenarioMethods()))
        .containsExactly("provide", "provideLong");
  }

  private static SplitModule split(ProcessingModel model, String simpleName) {
    return model.splitModules().stream()
        .filter(s -> s.module().getSimpleName().contentEquals(simpleName))
        .findFirst()
        .orElseThrow();
  }

  private static List<String> names(List<ExecutableElement> methods) {
    return methods.stream().map(m -> m.getSimpleName().toString()).toList();
  }

  @Test
  void qualifiedRootProvisionMethodsAreExcludedFromDispatch() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            source(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "import jakarta.inject.Named;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {",
                "  String name();",
                "  @Named(\"other\") String otherName();",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().value().rootProvisionMethods().values()).containsExactly("name");
  }

  /**
   * Compiles {@code test.SomeModule} (the given import line followed by the given body lines)
   * registered on a root component, capturing the result of {@link BuildProcessingModelStep}.
   */
  private static Compilation compileWithScopedModule(
      AtomicReference<StepResult<ProcessingModel>> captured,
      String extraImport,
      String... moduleBodyLines) {
    List<String> moduleLines = new ArrayList<>();
    moduleLines.add(extraImport);
    moduleLines.add("@Module");
    moduleLines.add("public class SomeModule {");
    moduleLines.addAll(List.of(moduleBodyLines));
    moduleLines.add("}");

    return compileModel(
        captured,
        "test.SomeModule.class",
        source("test.SomeService", "package test;", "public class SomeService {}"),
        module("SomeModule", moduleLines.toArray(String[]::new)));
  }

  /**
   * Compiles {@code sources} plus a root {@code test.AppComponent} listing {@code
   * componentModules}, capturing the result of {@link BuildProcessingModelStep}.
   */
  private static Compilation compileModel(
      AtomicReference<StepResult<ProcessingModel>> captured,
      String componentModules,
      JavaFileObject... sources) {
    List<JavaFileObject> allSources = new ArrayList<>(List.of(sources));
    allSources.add(
        source(
            "test.AppComponent",
            "package test;",
            "import dagger.Component;",
            "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
            "@CucumberDaggerConfiguration",
            "@Component(modules = {" + componentModules + "})",
            "public interface AppComponent {}"));
    return StepTestSupport.compile(
        ctx -> {
          TypeElement root =
              ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
          CollectedStepDefs input =
              new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
          captured.set(new BuildProcessingModelStep().execute(ctx, input));
        },
        allSources.toArray(JavaFileObject[]::new));
  }

  /** Builds {@code test.<simpleName>} with the common Dagger module imports prepended. */
  private static JavaFileObject module(String simpleName, String... lines) {
    List<String> allLines = new ArrayList<>();
    allLines.add("package test;");
    allLines.add("import dagger.Module;");
    allLines.add("import dagger.Provides;");
    allLines.add("import dev.joss.dagger.cucumber.api.ScenarioScope;");
    allLines.addAll(List.of(lines));
    return source("test." + simpleName, allLines.toArray(String[]::new));
  }

  private static JavaFileObject source(String fullyQualifiedName, String... lines) {
    return JavaFileObjects.forSourceLines(fullyQualifiedName, lines);
  }

  @Test
  void rootProvisionMethodsCollectedFromRootInterface() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            JavaFileObjects.forSourceLines(
                "test.PriceList", "package test;", "public class PriceList {}"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {",
                "  PriceList priceList();",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    ProcessingModel model = captured.get().value();
    assertThat(model.rootProvisionMethods()).hasSize(1);
    assertThat(model.rootProvisionMethods().values()).containsExactly("priceList");
  }

  @Test
  void rootProvisionMethodsEmptyWhenRootInterfaceHasNone() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    assertThat(captured.get().value().rootProvisionMethods()).isEmpty();
  }

  @Test
  void rootProvisionMethodsListedInModel() {
    AtomicReference<StepResult<ProcessingModel>> captured = new AtomicReference<>();

    Compilation compilation =
        StepTestSupport.compile(
            ctx -> {
              TypeElement root =
                  ctx.processingEnv.getElementUtils().getTypeElement("test.AppComponent");
              CollectedStepDefs input =
                  new CollectedStepDefs(root, "test", new LinkedHashMap<>(), null);
              captured.set(new BuildProcessingModelStep().execute(ctx, input));
            },
            JavaFileObjects.forSourceLines(
                "test.ServiceA", "package test;", "public class ServiceA {}"),
            JavaFileObjects.forSourceLines(
                "test.ServiceB", "package test;", "public class ServiceB {}"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {",
                "  ServiceA serviceA();",
                "  ServiceB serviceB();",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(captured.get().isFailed()).isFalse();
    ProcessingModel model = captured.get().value();
    assertThat(model.rootProvisionMethods()).hasSize(2);
    assertThat(model.rootProvisionMethods().values()).containsExactly("serviceA", "serviceB");
  }
}
