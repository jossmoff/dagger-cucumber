package dev.joss.dagger.cucumber.processor;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;

/**
 * Centralizes all {@link TypeElement} lookups used throughout the processor pipeline. Fields are
 * {@code null} when the corresponding type is not on the compilation classpath, preserving the
 * existing null-guard pattern.
 */
final class KnownTypes {

  static final String API_PKG = "dev.joss.dagger.cucumber.api";
  static final String GENERATED_PKG = "dev.joss.dagger.cucumber.generated";

  /** {@code dev.joss.dagger.cucumber.api.CucumberDaggerConfiguration} */
  final TypeElement cucumberDaggerConfiguration;

  /** {@code dev.joss.dagger.cucumber.api.ScenarioScope} */
  final TypeElement scenarioScope;

  /** {@code dagger.Component} */
  final TypeElement daggerComponent;

  /** {@code dagger.Component.Builder} - inner annotation type inside {@code dagger.Component} */
  final TypeElement daggerComponentBuilder;

  /** {@code dagger.Module} */
  final TypeElement daggerModule;

  /** {@code dagger.Provides} */
  final TypeElement daggerProvides;

  /** {@code dagger.Binds} */
  final TypeElement daggerBinds;

  /** {@code dagger.BindsOptionalOf} */
  final TypeElement daggerBindsOptionalOf;

  /** {@code dagger.multibindings.Multibinds} */
  final TypeElement daggerMultibinds;

  /** {@code dagger.multibindings.IntoSet} */
  final TypeElement daggerIntoSet;

  /** {@code dagger.multibindings.IntoMap} */
  final TypeElement daggerIntoMap;

  /** {@code dagger.multibindings.ElementsIntoSet} */
  final TypeElement daggerElementsIntoSet;

  /** {@code dagger.BindsInstance} */
  final TypeElement daggerBindsInstance;

  /** {@code dagger.MapKey} */
  final TypeElement daggerMapKey;

  /** {@code dagger.Subcomponent} */
  final TypeElement daggerSubcomponent;

  /** {@code dagger.Subcomponent.Builder} */
  final TypeElement daggerSubcomponentBuilder;

  /** {@code dagger.Subcomponent.Factory} */
  final TypeElement daggerSubcomponentFactory;

  /** {@code dagger.assisted.AssistedFactory} */
  final TypeElement daggerAssistedFactory;

  /** {@code dagger.assisted.AssistedInject} */
  final TypeElement daggerAssistedInject;

  /** {@code dagger.assisted.Assisted} */
  final TypeElement daggerAssisted;

  /** {@code javax.inject.Inject} - legacy injection annotation, still accepted by Dagger */
  final TypeElement javaxInject;

  /** {@code dagger.Reusable} - a scope that Dagger allows in any component */
  final TypeElement daggerReusable;

  /** {@code jakarta.inject.Inject} */
  final TypeElement jakartaInject;

  /**
   * {@code jakarta.inject.Scope} - meta-annotation for scope annotations such as {@code @Singleton}
   */
  final TypeElement jakartaScope;

  /**
   * {@code jakarta.inject.Qualifier} - meta-annotation for qualifier annotations such as
   * {@code @Named}
   */
  final TypeElement jakartaQualifier;

  /** {@code javax.inject.Scope} - legacy scope meta-annotation, still accepted by Dagger */
  final TypeElement javaxScope;

  /** {@code javax.inject.Qualifier} - legacy qualifier meta-annotation, still accepted by Dagger */
  final TypeElement javaxQualifier;

  KnownTypes(ProcessingEnvironment processingEnv) {
    Elements elements = processingEnv.getElementUtils();
    cucumberDaggerConfiguration = elements.getTypeElement(API_PKG + ".CucumberDaggerConfiguration");
    scenarioScope = elements.getTypeElement(API_PKG + ".ScenarioScope");
    daggerComponent = elements.getTypeElement("dagger.Component");
    daggerComponentBuilder = elements.getTypeElement("dagger.Component.Builder");
    daggerModule = elements.getTypeElement("dagger.Module");
    daggerProvides = elements.getTypeElement("dagger.Provides");
    daggerBinds = elements.getTypeElement("dagger.Binds");
    daggerBindsOptionalOf = elements.getTypeElement("dagger.BindsOptionalOf");
    daggerMultibinds = elements.getTypeElement("dagger.multibindings.Multibinds");
    daggerIntoSet = elements.getTypeElement("dagger.multibindings.IntoSet");
    daggerIntoMap = elements.getTypeElement("dagger.multibindings.IntoMap");
    daggerElementsIntoSet = elements.getTypeElement("dagger.multibindings.ElementsIntoSet");
    daggerBindsInstance = elements.getTypeElement("dagger.BindsInstance");
    daggerMapKey = elements.getTypeElement("dagger.MapKey");
    daggerSubcomponent = elements.getTypeElement("dagger.Subcomponent");
    daggerSubcomponentBuilder = elements.getTypeElement("dagger.Subcomponent.Builder");
    daggerSubcomponentFactory = elements.getTypeElement("dagger.Subcomponent.Factory");
    daggerAssistedFactory = elements.getTypeElement("dagger.assisted.AssistedFactory");
    daggerAssistedInject = elements.getTypeElement("dagger.assisted.AssistedInject");
    daggerAssisted = elements.getTypeElement("dagger.assisted.Assisted");
    javaxInject = elements.getTypeElement("javax.inject.Inject");
    daggerReusable = elements.getTypeElement("dagger.Reusable");
    jakartaInject = elements.getTypeElement("jakarta.inject.Inject");
    jakartaScope = elements.getTypeElement("jakarta.inject.Scope");
    jakartaQualifier = elements.getTypeElement("jakarta.inject.Qualifier");
    javaxScope = elements.getTypeElement("javax.inject.Scope");
    javaxQualifier = elements.getTypeElement("javax.inject.Qualifier");
  }
}
