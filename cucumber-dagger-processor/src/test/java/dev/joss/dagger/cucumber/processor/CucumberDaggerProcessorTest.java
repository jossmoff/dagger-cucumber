package dev.joss.dagger.cucumber.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.api.Test;

class CucumberDaggerProcessorTest {

  private static Compilation compile(javax.tools.JavaFileObject... sources) {
    return javac().withProcessors(new CucumberDaggerProcessor()).compile(sources);
  }

  @Test
  void validRootComponentGeneratesAllExpectedFiles() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(compilation).generatedSourceFile("test.GeneratedScopedModule");
    assertThat(compilation).generatedSourceFile("test.GeneratedScopedComponent");
    assertThat(compilation).generatedSourceFile("test.CucumberDaggerModule");
    assertThat(compilation).generatedSourceFile("test.GeneratedCucumberAppComponent");
    assertThat(compilation)
        .generatedSourceFile("dev.joss.dagger.cucumber.generated.GeneratedComponentResolver");
  }

  @Test
  void singletonScopeAnnotationCopiedToGeneratedWrapper() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "import jakarta.inject.Singleton;",
                "@CucumberDaggerConfiguration",
                "@Singleton",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("@Singleton");
  }

  @Test
  void userModulesIncludedInGeneratedWrapperComponent() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppModule",
                "package test;",
                "import dagger.Module;",
                "@Module",
                "public class AppModule {}"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {AppModule.class})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("AppModule.class");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("CucumberDaggerModule.class");
  }

  @Test
  void generatedWrapperExtendsUserRootInterface() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("AppComponent");
  }

  @Test
  void stepDefClassGeneratesProvisionMethodInScopedComponent() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.MySteps",
                "package test;",
                "import jakarta.inject.Inject;",
                "public class MySteps {",
                "  @Inject public MySteps() {}",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testMySteps()");
  }

  @Test
  void scenarioScopeModuleMethodGeneratesProvisionMethodInScopedComponent() {
    Compilation compilation =
        compile(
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
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testSomeService()");
  }

  @Test
  void rootProvisionMethodsAppearsInGeneratedResolver() {
    Compilation compilation =
        compile(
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
    assertThat(compilation)
        .generatedSourceFile("dev.joss.dagger.cucumber.generated.GeneratedComponentResolver")
        .contentsAsUtf8String()
        .contains("priceList()");
  }

  @Test
  void multipleRootComponentsEmitsCompileError() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.First",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface First {}"),
            JavaFileObjects.forSourceLines(
                "test.Second",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface Second {}"));

    assertThat(compilation).failed();
    assertThat(compilation).hadErrorContaining("Only one @CucumberDaggerConfiguration is allowed");
  }

  @Test
  void rootOnClassEmitsCompileError() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "public class AppComponent {}"));

    assertThat(compilation).failed();
    assertThat(compilation)
        .hadErrorContaining("@CucumberDaggerConfiguration can only be applied to interfaces");
  }

  @Test
  void componentBuilderGeneratesBuilderInWrapper() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {",
                "  @Component.Builder",
                "  interface Builder {",
                "    AppComponent build();",
                "  }",
                "}"));

    assertThat(compilation).succeeded();
    // Generated wrapper must declare an inner @Component.Builder extending AppComponent.Builder
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("@Component.Builder");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("AppComponent.Builder");
    // build() return type must be the wrapper type, not the user's interface type
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("GeneratedCucumberAppComponent build()");
  }

  @Test
  void componentWithoutBuilderHasNoBuilderInWrapper() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .doesNotContain("@Component.Builder");
  }

  @Test
  void qualifiedScenarioScopeProviderMethodsAreIncludedWithoutProvisionMethods() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.SomeModule.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeModule",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Named;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope @Named(\"primary\")",
                "  public static SomeService providePrimary() { return new SomeService(); }",
                "  @Provides @ScenarioScope @Named(\"secondary\")",
                "  public static SomeService provideSecondary() { return new SomeService(); }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.MySteps",
                "package test;",
                "import jakarta.inject.Inject;",
                "import jakarta.inject.Named;",
                "public class MySteps {",
                "  @Inject public MySteps(",
                "      @Named(\"primary\") SomeService primary,",
                "      @Named(\"secondary\") SomeService secondary) {}",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedModule")
        .contentsAsUtf8String()
        .contains("SomeModule.class");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testMySteps()");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .doesNotContain("testSomeService()");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .doesNotContain("SomeModule.class");
  }

  @Test
  void parameterizedScenarioScopeBindingsAreLeftOutOfClassKeyedDispatch() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.ChildModule.class, test.DirectModule.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.BaseModule",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public abstract class BaseModule<T> {",
                "  @Provides @ScenarioScope T provide() { return create(); }",
                "  abstract T create();",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.ChildModule",
                "package test;",
                "import dagger.Module;",
                "import java.util.ArrayList;",
                "import java.util.List;",
                "@Module",
                "public class ChildModule extends BaseModule<List<String>> {",
                "  @Override List<String> create() { return new ArrayList<>(); }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.DirectModule",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import java.util.HashMap;",
                "import java.util.Map;",
                "@Module",
                "public class DirectModule {",
                "  @Provides @ScenarioScope",
                "  static Map<String, Integer> provide() { return new HashMap<>(); }",
                "}"));

    // Compilation includes the generated sources, so an invalid List<String>.class would fail it.
    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("dev.joss.dagger.cucumber.generated.GeneratedComponentResolver")
        .contentsAsUtf8String()
        .doesNotContain("List<String>");
    assertThat(compilation)
        .generatedSourceFile("dev.joss.dagger.cucumber.generated.GeneratedComponentResolver")
        .contentsAsUtf8String()
        .doesNotContain("Map<String, Integer>");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedModule")
        .contentsAsUtf8String()
        .contains("ChildModule.class");
  }

  @Test
  void parameterizedRootProvisionMethodsAreLeftOutOfClassKeyedDispatch() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "import java.util.List;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {",
                "  List<String> names();",
                "  String[] tags();",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("dev.joss.dagger.cucumber.generated.GeneratedComponentResolver")
        .contentsAsUtf8String()
        .doesNotContain("List<String>");
    assertThat(compilation)
        .generatedSourceFile("dev.joss.dagger.cucumber.generated.GeneratedComponentResolver")
        .contentsAsUtf8String()
        .contains("String[].class");
  }

  @Test
  void mixedScopeModuleIsSplitIntoGeneratedRootAndScenarioModules() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Outer.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Outer",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Named;",
                "import jakarta.inject.Singleton;",
                "public class Outer {",
                "  @Module",
                "  public static class Mixed {",
                "    private final String prefix;",
                "    Mixed(@Named(\"prefix\") String prefix) { this.prefix = prefix; }",
                "    @Provides @Singleton @Named(\"name\") String provideName() { return prefix; }",
                "    @Provides @ScenarioScope",
                "    static SomeService provideService(@Named(\"name\") String name) {",
                "      return new SomeService();",
                "    }",
                "  }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.Outer_Mixed_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("return moduleInstance.get().provideName()");
    assertThat(compilation)
        .generatedSourceFile("test.Outer_Mixed_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("return new Outer_Mixed_CucumberModuleInstance(new Outer.Mixed(prefix))");
    assertThat(compilation)
        .generatedSourceFile("test.Outer_Mixed_CucumberScenarioBindings")
        .contentsAsUtf8String()
        .contains("@Named(\"name\") String name");
    assertThat(compilation)
        .generatedSourceFile("test.Outer_Mixed_CucumberScenarioBindings")
        .contentsAsUtf8String()
        .contains("return Outer.Mixed.provideService(name)");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedModule")
        .contentsAsUtf8String()
        .contains("Outer_Mixed_CucumberScenarioBindings.class");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testSomeService()");
    // The root component declares no scope, but the shared module instance needs one.
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("@Singleton");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("Outer_Mixed_CucumberRootBindings.class");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .doesNotContain("Outer.Mixed.class");
  }

  @Test
  void splitModuleKeepsSubcomponentDeclarationsOnRootSide() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Outer.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Child",
                "package test;",
                "import dagger.Subcomponent;",
                "@Subcomponent",
                "public interface Child {",
                "  @Subcomponent.Builder interface Builder { Child build(); }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Inner",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Inner {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Outer",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module(includes = Inner.class, subcomponents = Child.class)",
                "public class Outer {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    // Outer has no root-side bindings of its own, but its subcomponent declaration must survive.
    assertThat(compilation)
        .generatedSourceFile("test.Outer_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("subcomponents = {Child.class}");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("Outer_CucumberRootBindings.class");
  }

  @Test
  void inheritedStaticBindingsAreCalledThroughTheSplitModule() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.base.Base",
                "package test.base;",
                "import dagger.Provides;",
                "import jakarta.inject.Singleton;",
                "abstract class Base {",
                "  @Provides @Singleton public static String provideName() { return \"name\"; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.base.PublicMiddle",
                "package test.base;",
                "public abstract class PublicMiddle extends Base {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class Mixed extends test.base.PublicMiddle {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    // The package-private Base is not accessible from package test, so the generated call must
    // go through Mixed; the generated sources are compiled, so Base.provideName() would fail.
    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.Mixed_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("return Mixed.provideName()");
  }

  @Test
  void packagePrivateModuleIncludedBySplitModuleStaysBehindGeneratedHalves() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.mixed.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.mixed.SomeService", "package test.mixed;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.mixed.Helper",
                "package test.mixed;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "@Module",
                "final class Helper {",
                "  @Provides static Long provideLong() { return 1L; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.mixed.Mixed",
                "package test.mixed;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module(includes = Helper.class)",
                "public class Mixed {",
                "  @Provides @Singleton static String provideName() { return \"name\"; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    // Generated sources are compiled: a Helper.class literal in package test would not compile.
    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.mixed.Mixed_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("includes = {Helper.class}");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .doesNotContain("Helper");
  }

  @Test
  void builderSetterForSplitModuleIsDroppedFromWrapperBuilder() throws Exception {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "import jakarta.inject.Named;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder {",
                "    Builder mixed(Mixed module);",
                "    @BindsInstance Builder name(@Named(\"n\") String name);",
                "    AppComponent build();",
                "  }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Named;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  private final String prefix;",
                "  Mixed(@Named(\"n\") String prefix) { this.prefix = prefix; }",
                "  @Provides @Singleton Integer provideCount() { return prefix.length(); }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    String wrapper =
        compilation
            .generatedSourceFile("test.GeneratedCucumberAppComponent")
            .orElseThrow()
            .getCharContent(true)
            .toString();
    org.assertj.core.api.Assertions.assertThat(wrapper)
        .doesNotContain("extends AppComponent.Builder")
        .doesNotContain("mixed(")
        .contains("@BindsInstance")
        .contains("Builder name(@Named(\"n\") String name)")
        .contains("GeneratedCucumberAppComponent build()");
  }

  @Test
  void varargsBindingsKeepVarargsInDelegates() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  @SafeVarargs @Provides @Singleton",
                "  static String provideJoined(String... parts) { return \"\"; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    // Generated sources are compiled: @SafeVarargs on a non-varargs delegate would not compile.
    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.Mixed_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("...");
  }

  @Test
  void standaloneBuilderDropsOverrideAnnotations() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.BaseBuilder",
                "package test;",
                "public interface BaseBuilder<B> { B name(String name); }"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder extends BaseBuilder<Builder> {",
                "    @Override @BindsInstance Builder name(String name);",
                "    Builder mixed(Mixed module);",
                "    AppComponent build();",
                "  }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  Mixed(String name) {}",
                "  @Provides @Singleton Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    // Generated sources are compiled: @Override on the supertype-less builder would not compile.
    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .doesNotContain("@Override");
  }

  @Test
  void typeUseAnnotationsAreKeptOnDelegates() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.TypeNullable",
                "package test;",
                "import java.lang.annotation.*;",
                "@Target(ElementType.TYPE_USE) @Retention(RetentionPolicy.RUNTIME)",
                "public @interface TypeNullable {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  @Provides @Singleton static @TypeNullable String provideName() { return null; }",
                "  @Provides @ScenarioScope",
                "  static SomeService provide(@TypeNullable String name) { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.Mixed_CucumberRootBindings")
        .contentsAsUtf8String()
        .contains("static @TypeNullable String provideName()");
    assertThat(compilation)
        .generatedSourceFile("test.Mixed_CucumberScenarioBindings")
        .contentsAsUtf8String()
        .contains("@TypeNullable String name");
  }

  @Test
  void checkedConstructorExceptionsAreWrappedInTheInstanceProvider() throws Exception {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  Mixed() throws java.io.IOException {}",
                "  @Provides @Singleton Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    String root =
        compilation
            .generatedSourceFile("test.Mixed_CucumberRootBindings")
            .orElseThrow()
            .getCharContent(true)
            .toString();
    org.assertj.core.api.Assertions.assertThat(root)
        .doesNotContain("throws")
        .contains("catch (Throwable e)")
        .contains("Failed to create module test.Mixed");
  }

  @Test
  void unscopedRootComponentTakesTheScopeOfStaticSplitBindings() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  @Provides @Singleton static Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("@Singleton");
  }

  @Test
  void collidingGeneratedModuleNamesAreReported() {
    String[] mixedBody = {
      "  @Provides @Singleton static Integer provideCount() { return 1; }",
      "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
    };
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Outer.Inner.class, test.Outer_Inner.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Outer",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "public class Outer {",
                "  @Module public static class Inner {",
                mixedBody[0],
                mixedBody[1],
                "  }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Outer_Inner",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Outer_Inner {",
                "  @Provides @Singleton static Long provideLong() { return 1L; }",
                "  @Provides @ScenarioScope static Short provideShort() { return 1; }",
                "}"));

    assertThat(compilation)
        .hadErrorContaining(
            "Modules test.Outer.Inner and test.Outer_Inner are both split between the root and"
                + " per-scenario components");
    // Reported before generation, so there is no cascade of missing generated symbols.
    assertThat(compilation).hadErrorCount(1);
  }

  @Test
  void standaloneBuilderKeepsTypeUseAnnotationsOnSetterParameters() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.TypeNullable",
                "package test;",
                "import java.lang.annotation.*;",
                "@Target(ElementType.TYPE_USE) @Retention(RetentionPolicy.RUNTIME)",
                "public @interface TypeNullable {}"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder {",
                "    @BindsInstance Builder name(@TypeNullable String name);",
                "    Builder mixed(Mixed module);",
                "    AppComponent build();",
                "  }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  Mixed(String name) {}",
                "  @Provides @Singleton Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("name(@TypeNullable String name)");
  }

  @Test
  void splitModuleSetterInheritedFromGenericSuperBuilderIsDropped() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.BaseBuilder",
                "package test;",
                "public interface BaseBuilder<B, M> { B module(M module); }"),
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder extends BaseBuilder<Builder, Mixed> {",
                "    @BindsInstance Builder name(String name);",
                "    AppComponent build();",
                "  }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  Mixed(String name) {}",
                "  @Provides @Singleton Integer provideCount() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .doesNotContain("extends AppComponent.Builder");
  }

  @Test
  void unscopedRootComponentTakesTheScopeOfRootModulesIncludedBySplitModules() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeService", "package test;", "public class SomeService {}"),
            JavaFileObjects.forSourceLines(
                "test.RootOnly",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "@Module",
                "public class RootOnly {",
                "  @Provides @javax.inject.Singleton static Integer provideCount() { return 1; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module(includes = RootOnly.class)",
                "public class Mixed {",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedCucumberAppComponent")
        .contentsAsUtf8String()
        .contains("import javax.inject.Singleton;");
  }

  @Test
  void stepDefsWithSameSimpleNameInDifferentPackagesGetUniqueProvisionMethods() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.checkout.CheckoutSteps",
                "package test.checkout;",
                "import jakarta.inject.Inject;",
                "public class CheckoutSteps {",
                "  @Inject public CheckoutSteps() {}",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.admin.CheckoutSteps",
                "package test.admin;",
                "import jakarta.inject.Inject;",
                "public class CheckoutSteps {",
                "  @Inject public CheckoutSteps() {}",
                "}"));

    assertThat(compilation).succeeded();
    // Both types must appear with distinct, FQN-derived method names
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testCheckoutCheckoutSteps()");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testAdminCheckoutSteps()");
    // The bare colliding name must not appear
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .doesNotContain("CheckoutSteps checkoutSteps()");
  }

  @Test
  void scopedProvidersWithSameSimpleReturnTypeInDifferentPackagesGetUniqueProvisionMethods() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.checkout.Basket", "package test.checkout;", "public class Basket {}"),
            JavaFileObjects.forSourceLines(
                "test.admin.Basket", "package test.admin;", "public class Basket {}"),
            JavaFileObjects.forSourceLines(
                "test.SomeModule",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class SomeModule {",
                "  @Provides @ScenarioScope",
                "  public static test.checkout.Basket provideCheckoutBasket() {",
                "    return new test.checkout.Basket();",
                "  }",
                "  @Provides @ScenarioScope",
                "  public static test.admin.Basket provideAdminBasket() {",
                "    return new test.admin.Basket();",
                "  }",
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
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testCheckoutBasket()");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .contains("testAdminBasket()");
    assertThat(compilation)
        .generatedSourceFile("test.GeneratedScopedComponent")
        .contentsAsUtf8String()
        .doesNotContain("Basket basket()");
  }

  private static final javax.tools.JavaFileObject SOME_SERVICE =
      JavaFileObjects.forSourceLines(
          "test.SomeService", "package test;", "public class SomeService {}");

  private static String generated(Compilation compilation, String name) throws Exception {
    return compilation.generatedSourceFile(name).orElseThrow().getCharContent(true).toString();
  }

  @Test
  void perScenarioInstanceBindingsUseAModuleInstanceCreatedPerScenario() throws Exception {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "import jakarta.inject.Singleton;",
                "@Module",
                "public class Mixed {",
                "  private final java.util.List<String> log = new java.util.ArrayList<>();",
                "  @Provides @Singleton Integer provideCount() { return log.size(); }",
                "  @Provides @ScenarioScope SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.Mixed_CucumberRootBindings"))
        .contains("@Singleton")
        .contains("Mixed_CucumberModuleInstance cucumberDaggerModuleInstance()")
        .contains("Integer provideCount(Mixed_CucumberModuleInstance moduleInstance)");
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.Mixed_CucumberScenarioBindings"))
        .contains("@ScenarioScope")
        .contains("Mixed_CucumberScenarioModuleInstance cucumberDaggerScenarioModuleInstance()")
        .contains("SomeService provide(Mixed_CucumberScenarioModuleInstance moduleInstance)");
    assertThat(compilation).generatedSourceFile("test.Mixed_CucumberScenarioModuleInstance");
  }

  @Test
  void unscopedRootTakesEveryScopeInstalledThroughSplitModules() throws Exception {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {}"),
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Legacy",
                "package test;",
                "@dagger.Module",
                "public class Legacy {",
                "  @dagger.Provides @javax.inject.Singleton static Integer count() { return 1; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module(includes = Legacy.class)",
                "public class Mixed {",
                "  @Provides @jakarta.inject.Singleton static String name() { return \"\"; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.GeneratedCucumberAppComponent"))
        .contains("import jakarta.inject.Singleton;")
        .contains("@Singleton\n@javax.inject.Singleton\n");
  }

  @Test
  void builderSetterForAModuleOnlyInstalledPerScenarioIsDropped() throws Exception {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.BindsInstance;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Mixed.class})",
                "public interface AppComponent {",
                "  @Component.Builder interface Builder {",
                "    Builder scenario(ScenarioModule module);",
                "    @BindsInstance Builder name(String name);",
                "    AppComponent build();",
                "  }",
                "}"),
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.ScenarioModule",
                "package test;",
                "@dagger.Module",
                "public class ScenarioModule {",
                "  @dagger.Provides @dev.joss.dagger.cucumber.api.ScenarioScope",
                "  static SomeService provide() { return new SomeService(); }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "@dagger.Module(includes = ScenarioModule.class)",
                "public class Mixed {",
                "  @dagger.Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                "}"));

    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.GeneratedCucumberAppComponent"))
        .doesNotContain("extends AppComponent.Builder")
        .doesNotContain("scenario(")
        .contains("Builder name(String name)");
  }

  /** Generates {@code test.HelperModule} in the first round, as another annotation processor. */
  @javax.annotation.processing.SupportedAnnotationTypes("*")
  static final class HelperModuleProcessor extends javax.annotation.processing.AbstractProcessor {
    private boolean done = false;

    @Override
    public javax.lang.model.SourceVersion getSupportedSourceVersion() {
      return javax.lang.model.SourceVersion.latestSupported();
    }

    @Override
    public boolean process(
        java.util.Set<? extends javax.lang.model.element.TypeElement> _annotations,
        javax.annotation.processing.RoundEnvironment _roundEnv) {
      if (done) return false;
      done = true;
      try (java.io.Writer writer =
          processingEnv.getFiler().createSourceFile("test.HelperModule").openWriter()) {
        writer.write(
            "package test;\n"
                + "@dagger.Module public class HelperModule {\n"
                + "  @dagger.Provides static Long provideLong() { return 1L; }\n"
                + "}\n");
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
      return false;
    }
  }

  private static final javax.tools.JavaFileObject MIXED_INCLUDING_HELPER =
      JavaFileObjects.forSourceLines(
          "test.Mixed",
          "package test;",
          "import dagger.Module;",
          "import dagger.Provides;",
          "import dev.joss.dagger.cucumber.api.ScenarioScope;",
          "@Module(includes = HelperModule.class)",
          "public class Mixed {",
          "  @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
          "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
          "}");

  private static final javax.tools.JavaFileObject COMPONENT_WITH_MIXED =
      JavaFileObjects.forSourceLines(
          "test.AppComponent",
          "package test;",
          "import dagger.Component;",
          "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
          "@CucumberDaggerConfiguration",
          "@Component(modules = {test.Mixed.class})",
          "public interface AppComponent {}");

  @Test
  void splitModuleIncludingAModuleGeneratedByAnotherProcessorWaitsForIt() throws Exception {
    Compilation compilation =
        javac()
            .withProcessors(new CucumberDaggerProcessor(), new HelperModuleProcessor())
            .compile(COMPONENT_WITH_MIXED, SOME_SERVICE, MIXED_INCLUDING_HELPER);

    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.Mixed_CucumberRootBindings"))
        .contains("HelperModule.class");
  }

  @Test
  void includeThatNeverResolvesIsReportedInTheFinalRound() {
    Compilation compilation = compile(COMPONENT_WITH_MIXED, SOME_SERVICE, MIXED_INCLUDING_HELPER);

    assertThat(compilation)
        .hadErrorContaining(
            "cucumber-dagger cannot lay out the modules of test.AppComponent: the @Module or"
                + " @Component annotation of test.Mixed refers to a type that does not exist");
  }

  /** Generates {@code other.Gen} in the first round, as another annotation processor would. */
  @javax.annotation.processing.SupportedAnnotationTypes("*")
  static final class GeneratedTypeProcessor extends javax.annotation.processing.AbstractProcessor {
    private boolean done = false;

    @Override
    public javax.lang.model.SourceVersion getSupportedSourceVersion() {
      return javax.lang.model.SourceVersion.latestSupported();
    }

    @Override
    public boolean process(
        java.util.Set<? extends javax.lang.model.element.TypeElement> _annotations,
        javax.annotation.processing.RoundEnvironment _roundEnv) {
      if (done) return false;
      done = true;
      try (java.io.Writer writer =
          processingEnv.getFiler().createSourceFile("other.Gen").openWriter()) {
        writer.write("package other;\npublic class Gen {}\n");
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
      return false;
    }
  }

  @Test
  void splitModuleUsingATypeGeneratedInAnotherPackageWaitsForIt() throws Exception {
    Compilation compilation =
        javac()
            .withProcessors(new CucumberDaggerProcessor(), new GeneratedTypeProcessor())
            .compile(
                COMPONENT_WITH_MIXED,
                JavaFileObjects.forSourceLines(
                    "test.Mixed",
                    "package test;",
                    "import dagger.Module;",
                    "import dagger.Provides;",
                    "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                    "import other.Gen;",
                    "@Module",
                    "public class Mixed {",
                    "  @Provides @jakarta.inject.Singleton static Gen gen() { return new Gen(); }",
                    "  @Provides @ScenarioScope static String name(Gen gen) { return \"\"; }",
                    "}"));

    // The delegates are generated once other.Gen exists, so they import it and compile.
    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.Mixed_CucumberRootBindings"))
        .contains("import other.Gen;");
  }

  @Test
  void moduleSplitOnlyBecauseOfItsIncludesSaysSoInItsGeneratedJavadoc() throws Exception {
    Compilation compilation =
        compile(
            COMPONENT_WITH_MIXED,
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Lines",
                "package test;",
                "@dagger.Module",
                "public class Lines {",
                "  @dagger.Provides static Long lines(SomeService service) { return 1L; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module(includes = Lines.class)",
                "public class Mixed {",
                "  @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.Lines_CucumberRootBindings"))
        .contains("Lines is included by a module that mixes scopes")
        .doesNotContain("Lines mixes");
  }

  @Test
  void rootComponentListingCucumberDaggerModuleStillGenerates() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {CucumberDaggerModule.class})",
                "public interface AppComponent {}"));

    // The listed module is this processor's own output; waiting for it would never end.
    assertThat(compilation).succeeded();
    assertThat(compilation).generatedSourceFile("test.GeneratedCucumberAppComponent");
  }

  @Test
  void checkedExceptionWrapperDoesNotClashWithAConstructorParameterNamedE() {
    Compilation compilation =
        compile(
            COMPONENT_WITH_MIXED,
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class Mixed {",
                "  Mixed(Long e) throws java.io.IOException {}",
                "  @Provides @jakarta.inject.Singleton Integer count() { return 1; }",
                "  @Provides @ScenarioScope SomeService provide() { return new SomeService(); }",
                "}"));

    // Generated sources are compiled: a second variable named e would not compile.
    assertThat(compilation).succeeded();
  }

  @Test
  void splitModuleIncludingAPackagePrivateSplitModuleFromItsSuperclassCompiles() {
    Compilation compilation =
        compile(
            COMPONENT_WITH_MIXED,
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "other.Inner",
                "package other;",
                "@dagger.Module",
                "class Inner {",
                "  @dagger.Provides @jakarta.inject.Singleton static Long id() { return 1L; }",
                "  @dagger.Provides @dev.joss.dagger.cucumber.api.ScenarioScope",
                "  static Double rate() { return 1.0; }",
                "}"),
            JavaFileObjects.forSourceLines(
                "other.Base",
                "package other;",
                "@dagger.Module(includes = Inner.class)",
                "public abstract class Base {}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class Mixed extends other.Base {",
                "  @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    // Only Inner's public generated halves are referenced from test, never Inner itself.
    assertThat(compilation).succeeded();
  }

  /** Generates {@code other.GenService}, an {@code @Inject} class, in the first round. */
  @javax.annotation.processing.SupportedAnnotationTypes("*")
  static final class InjectedTypeProcessor extends javax.annotation.processing.AbstractProcessor {
    private boolean done = false;

    @Override
    public javax.lang.model.SourceVersion getSupportedSourceVersion() {
      return javax.lang.model.SourceVersion.latestSupported();
    }

    @Override
    public boolean process(
        java.util.Set<? extends javax.lang.model.element.TypeElement> _annotations,
        javax.annotation.processing.RoundEnvironment _roundEnv) {
      if (done) return false;
      done = true;
      try (java.io.Writer writer =
          processingEnv.getFiler().createSourceFile("other.GenService").openWriter()) {
        writer.write(
            "package other;\npublic class GenService {\n"
                + "  @jakarta.inject.Inject public GenService(test.SomeService s) {}\n}\n");
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
      return false;
    }
  }

  @Test
  void injectClassUsingATypeGeneratedLaterIsPlacedOnceItExists() throws Exception {
    Compilation compilation =
        javac()
            .withProcessors(new CucumberDaggerProcessor(), new InjectedTypeProcessor())
            .compile(
                COMPONENT_WITH_MIXED,
                SOME_SERVICE,
                JavaFileObjects.forSourceLines(
                    "test.Reader",
                    "package test;",
                    "public class Reader {",
                    "  @jakarta.inject.Inject Reader(other.GenService service) {}",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "test.Mixed",
                    "package test;",
                    "import dagger.Module;",
                    "import dagger.Provides;",
                    "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                    "@Module",
                    "public class Mixed {",
                    "  @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                    "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                    "  @Provides static Long lines(Reader reader) { return 1L; }",
                    "}"));

    // other.GenService needs the per-scenario SomeService, so lines() belongs per scenario. In
    // round 1 the type does not exist yet, which would have left lines() on the root.
    assertThat(compilation).succeeded();
    org.assertj.core.api.Assertions.assertThat(
            generated(compilation, "test.Mixed_CucumberScenarioBindings"))
        .contains("Long lines(");
  }

  @Test
  void includeThatNeverResolvesLeavesNoCucumberDaggerModuleBehind() {
    Compilation compilation = compile(COMPONENT_WITH_MIXED, SOME_SERVICE, MIXED_INCLUDING_HELPER);

    // An early CucumberDaggerModule would refer to GeneratedScopedComponent, never generated once
    // the layout fails, adding errors that hide the real one.
    assertThat(compilation).failed();
    org.assertj.core.api.Assertions.assertThat(compilation.errors())
        .noneMatch(error -> error.getMessage(null).contains("GeneratedScopedComponent"));
  }

  @Test
  void moduleIncludingCucumberDaggerModuleStillGenerates() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.AppModule.class, test.Mixed.class})",
                "public interface AppComponent {}"),
            JavaFileObjects.forSourceLines(
                "test.AppModule",
                "package test;",
                "@dagger.Module(includes = CucumberDaggerModule.class)",
                "public class AppModule {}"),
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class Mixed {",
                "  @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "}"));

    // Once generated, CucumberDaggerModule refers to types generated after the layout; walking it
    // would wait for them until the final round.
    assertThat(compilation).succeeded();
    assertThat(compilation).generatedSourceFile("test.GeneratedCucumberAppComponent");
  }

  @Test
  void injectClassUsingATypeThatNeverResolvesIsReportedInTheFinalRound() {
    Compilation compilation =
        compile(
            COMPONENT_WITH_MIXED,
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Reader",
                "package test;",
                "public class Reader {",
                "  @jakarta.inject.Inject Reader(other.GenService service) {}",
                "}"),
            JavaFileObjects.forSourceLines(
                "test.Mixed",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "@Module",
                "public class Mixed {",
                "  @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  @Provides static Long lines(Reader reader) { return 1L; }",
                "}"));

    // Generating in the final round would leave the wrapper unprocessed by Dagger.
    assertThat(compilation)
        .hadErrorContaining(
            "cucumber-dagger cannot lay out the modules of test.AppComponent: parameter service of"
                + " the constructor of test.Reader refers to a type that does not exist");
  }

  @Test
  void layoutErrorsAreReportedOnceWhenPlacementWaitsForAType() {
    Compilation compilation =
        javac()
            .withProcessors(new CucumberDaggerProcessor(), new InjectedTypeProcessor())
            .compile(
                COMPONENT_WITH_MIXED,
                SOME_SERVICE,
                JavaFileObjects.forSourceLines(
                    "test.Reader",
                    "package test;",
                    "public class Reader {",
                    "  @jakarta.inject.Inject Reader(other.GenService service) {}",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "test.Mixed",
                    "package test;",
                    "import dagger.Module;",
                    "import dagger.Provides;",
                    "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                    "@Module",
                    "public class Mixed {",
                    "  Mixed(Integer a) {}",
                    "  Mixed(Long b) {}",
                    "  @Provides @jakarta.inject.Singleton Integer count() { return 1; }",
                    "  @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                    "  @Provides static Long lines(Reader reader) { return 1L; }",
                    "}"));

    assertThat(compilation).hadErrorCount(1);
  }

  @Test
  void privateSplitModuleIncludedByANestedSplitModuleIsReported() {
    Compilation compilation =
        compile(
            JavaFileObjects.forSourceLines(
                "test.AppComponent",
                "package test;",
                "import dagger.Component;",
                "import dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration;",
                "@CucumberDaggerConfiguration",
                "@Component(modules = {test.Outer.Mixed.class})",
                "public interface AppComponent {}"),
            SOME_SERVICE,
            JavaFileObjects.forSourceLines(
                "test.Outer",
                "package test;",
                "import dagger.Module;",
                "import dagger.Provides;",
                "import dev.joss.dagger.cucumber.api.ScenarioScope;",
                "public class Outer {",
                "  @Module(includes = Inner.class)",
                "  public static class Mixed {",
                "    @Provides @jakarta.inject.Singleton static Integer count() { return 1; }",
                "    @Provides @ScenarioScope static SomeService provide() { return new SomeService(); }",
                "  }",
                "  @Module",
                "  private static class Inner {",
                "    @Provides @jakarta.inject.Singleton static Long id() { return 1L; }",
                "    @Provides @ScenarioScope static Double rate() { return 1.0; }",
                "  }",
                "}"));

    // Inner's own generated halves are top-level classes, which could not call it.
    assertThat(compilation).hadErrorContaining("test.Outer.Inner is not accessible there");
  }
}
