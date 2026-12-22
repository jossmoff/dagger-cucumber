package dev.joss.dagger.cucumber.processor;

import com.palantir.javapoet.AnnotationSpec;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterSpec;
import com.palantir.javapoet.TypeName;
import com.palantir.javapoet.TypeSpec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

/**
 * Generates the delegate modules for a {@link SplitModule}, all in the split module's own package
 * so that package-private methods and constructors stay accessible:
 *
 * <ul>
 *   <li>{@code <Module>_CucumberRootBindings}: the bindings installed on the root wrapper
 *       component, plus the provider of the root module instance.
 *   <li>{@code <Module>_CucumberScenarioBindings}: the bindings installed in the per-scenario
 *       subcomponent, plus the provider of the per-scenario module instance.
 *   <li>{@code <Module>_CucumberModuleInstance} and {@code
 *       <Module>_CucumberScenarioModuleInstance}: holders for the module instance used by instance
 *       {@code @Provides} methods on each side, generated only when that side has one. As when
 *       Dagger installs a module itself, the root side creates one instance per component and the
 *       scenario side one per scenario. The holder types keep the module itself out of the binding
 *       graph.
 * </ul>
 *
 * <p>Each delegate copies the annotations of the original method and of its parameters (scope,
 * qualifiers, multibinding and map-key annotations, {@code @Nullable}, ...). {@code @Provides}
 * delegates call the original method; {@code @Binds}, {@code @BindsOptionalOf} and
 * {@code @Multibinds} delegates are declared again as abstract methods.
 */
final class SplitModuleGenerator {

  static final String ROOT_SUFFIX = "_CucumberRootBindings";
  static final String SCENARIO_SUFFIX = "_CucumberScenarioBindings";
  private static final String ROOT_INSTANCE_SUFFIX = "_CucumberModuleInstance";
  private static final String SCENARIO_INSTANCE_SUFFIX = "_CucumberScenarioModuleInstance";
  private static final String ROOT_INSTANCE_PROVIDER = "cucumberDaggerModuleInstance";
  private static final String SCENARIO_INSTANCE_PROVIDER = "cucumberDaggerScenarioModuleInstance";
  private static final ClassName SCENARIO_SCOPE =
      ClassName.get(KnownTypes.API_PKG, "ScenarioScope");
  private static final ClassName DAGGER_MODULE = ClassName.get("dagger", "Module");
  private static final ClassName DAGGER_PROVIDES = ClassName.get("dagger", "Provides");

  private final Types types;
  private final Elements elements;

  SplitModuleGenerator(ProcessingEnvironment processingEnv) {
    this.types = processingEnv.getTypeUtils();
    this.elements = processingEnv.getElementUtils();
  }

  /** Returns {@code {A.class, B.class}}, the class-literal array used in Dagger annotations. */
  static CodeBlock classLiterals(List<? extends TypeName> classes) {
    CodeBlock.Builder block = CodeBlock.builder().add("{");
    for (int i = 0; i < classes.size(); i++) {
      if (i > 0) block.add(", ");
      block.add("$T.class", classes.get(i));
    }
    return block.add("}").build();
  }

  /** Returns the generated root-side module for a split module. */
  static ClassName rootBindingsName(TypeElement module) {
    return generatedName(module, ROOT_SUFFIX);
  }

  /** Returns the generated scenario-side module for a split module. */
  static ClassName scenarioBindingsName(TypeElement module) {
    return generatedName(module, SCENARIO_SUFFIX);
  }

  private static ClassName generatedName(TypeElement module, String suffix) {
    ClassName moduleName = ClassName.get(module);
    return ClassName.get(
        moduleName.packageName(), String.join("_", moduleName.simpleNames()) + suffix);
  }

  /**
   * Generates the types for {@code split}.
   *
   * @param rootScope the scope of the root component, applied to the root module instance; may be
   *     {@code null} when the module has no root instance
   */
  List<TypeSpec> generate(SplitModule split, AnnotationSpec rootScope) {
    List<TypeSpec> generated = new ArrayList<>();
    TypeElement module = split.module();
    ClassName rootInstance =
        split.rootInstance() ? generatedName(module, ROOT_INSTANCE_SUFFIX) : null;
    ClassName scenarioInstance =
        split.scenarioInstance() ? generatedName(module, SCENARIO_INSTANCE_SUFFIX) : null;

    // Includes stay inside the split module's package (or another generated public module), so
    // package-private included modules remain accessible.
    List<TypeName> rootIncludes = new ArrayList<>();
    split.rootIncludes().forEach(m -> rootIncludes.add(ClassName.get(m)));
    split.splitIncludes().forEach(m -> rootIncludes.add(rootBindingsName(m)));
    TypeSpec.Builder root =
        bindingsModule(
            rootBindingsName(module),
            module,
            "root wrapper component",
            rootIncludes,
            split.rootSubcomponents(),
            splitReason(split));
    split.rootMethods().forEach(m -> root.addMethod(delegate(m, module, rootInstance)));
    if (rootInstance != null) {
      generated.add(instanceHolder(module, rootInstance, "the root component"));
      root.addMethod(instanceProvider(split, ROOT_INSTANCE_PROVIDER, rootInstance, rootScope));
    }
    generated.add(root.build());

    List<TypeName> scenarioIncludes = new ArrayList<>();
    split.scenarioIncludes().forEach(m -> scenarioIncludes.add(ClassName.get(m)));
    split.splitIncludes().forEach(m -> scenarioIncludes.add(scenarioBindingsName(m)));
    TypeSpec.Builder scenario =
        bindingsModule(
            scenarioBindingsName(module),
            module,
            "per-scenario subcomponent",
            scenarioIncludes,
            split.scenarioSubcomponents(),
            splitReason(split));
    split.scenarioMethods().forEach(m -> scenario.addMethod(delegate(m, module, scenarioInstance)));
    if (scenarioInstance != null) {
      generated.add(instanceHolder(module, scenarioInstance, "each scenario"));
      scenario.addMethod(
          instanceProvider(
              split,
              SCENARIO_INSTANCE_PROVIDER,
              scenarioInstance,
              AnnotationSpec.builder(SCENARIO_SCOPE).build()));
    }
    generated.add(scenario.build());
    return generated;
  }

  private static String splitReason(SplitModule split) {
    return split.mixesScopes()
        ? "mixes {@code @ScenarioScope} with other scopes"
        : "is included by a module that mixes scopes, and its module tree has bindings that need"
            + " the per-scenario component";
  }

  private static TypeSpec.Builder bindingsModule(
      ClassName name,
      TypeElement module,
      String side,
      List<TypeName> includes,
      List<TypeMirror> subcomponents,
      String reason) {
    AnnotationSpec.Builder moduleAnnotation = AnnotationSpec.builder(DAGGER_MODULE);
    if (!includes.isEmpty()) moduleAnnotation.addMember("includes", classLiterals(includes));
    if (!subcomponents.isEmpty()) {
      moduleAnnotation.addMember(
          "subcomponents", classLiterals(subcomponents.stream().map(TypeName::get).toList()));
    }
    return TypeSpec.classBuilder(name)
        .addJavadoc(
            "Bindings of {@link $T} installed in the $L. Generated by cucumber-dagger because $T"
                + " $L.\n",
            ClassName.get(module),
            side,
            ClassName.get(module),
            reason)
        .addAnnotation(moduleAnnotation.build())
        .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
        .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build());
  }

  private static TypeSpec instanceHolder(TypeElement module, ClassName name, String owner) {
    TypeName moduleType = TypeName.get(module.asType());
    return TypeSpec.classBuilder(name)
        .addJavadoc(
            "Holds the instance of {@link $T} used by its generated bindings for $L. Generated by"
                + " cucumber-dagger.\n",
            ClassName.get(module),
            owner)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .addField(moduleType, "module", Modifier.PRIVATE, Modifier.FINAL)
        .addMethod(
            MethodSpec.constructorBuilder()
                .addParameter(moduleType, "module")
                .addStatement("this.module = module")
                .build())
        .addMethod(
            MethodSpec.methodBuilder("get")
                .returns(moduleType)
                .addStatement("return module")
                .build())
        .build();
  }

  /** {@code @Provides @<scope> static Holder instance(<ctor params>) { new Holder(new M(...)) }} */
  private MethodSpec instanceProvider(
      SplitModule split, String methodName, ClassName instanceName, AnnotationSpec scope) {
    ExecutableElement constructor = split.constructor();
    ExecutableType constructorType = ModuleLayout.memberType(types, constructor, split.module());
    MethodSpec.Builder method =
        MethodSpec.methodBuilder(methodName)
            .addAnnotation(DAGGER_PROVIDES)
            .addAnnotation(scope)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .returns(instanceName);
    List<String> arguments = addParameters(method, constructor, constructorType);
    CodeBlock create =
        CodeBlock.of(
            "return new $T(new $T($L))",
            instanceName,
            TypeName.get(split.module().asType()),
            String.join(", ", arguments));
    // Dagger only allows unchecked exceptions on @Provides methods, so wrap checked ones. The
    // exception variable must not clash with a constructor parameter copied into this method.
    if (constructorType.getThrownTypes().stream().anyMatch(this::isChecked)) {
      String exception = uniqueName("e", constructor);
      method
          .beginControlFlow("try")
          .addStatement(create)
          .nextControlFlow("catch ($T | $T $L)", RuntimeException.class, Error.class, exception)
          .addStatement("throw $L", exception)
          .nextControlFlow("catch ($T $L)", Throwable.class, exception)
          .addStatement(
              "throw new $T($S, $L)",
              IllegalStateException.class,
              "Failed to create module " + split.module().getQualifiedName(),
              exception)
          .endControlFlow();
    } else {
      method.addStatement(create);
    }
    return method.varargs(constructor.isVarArgs()).build();
  }

  /** Generates the delegate for one binding method of the split module. */
  private MethodSpec delegate(
      ExecutableElement original, TypeElement module, ClassName instanceName) {
    ExecutableType memberType = ModuleLayout.memberType(types, original, module);
    MethodSpec.Builder method =
        MethodSpec.methodBuilder(original.getSimpleName().toString())
            .addModifiers(Modifier.PUBLIC)
            .returns(
                withTypeAnnotations(
                    memberType.getReturnType(), original.getReturnType(), original));
    // Applied after the parameters are added: javapoet requires the last one to be an array.
    boolean varargs = original.isVarArgs();
    copyAnnotations(original).forEach(method::addAnnotation);
    memberType.getThrownTypes().forEach(t -> method.addException(TypeName.get(t)));

    if (original.getModifiers().contains(Modifier.ABSTRACT)) {
      method.addModifiers(Modifier.ABSTRACT);
      addParameters(method, original, memberType);
      return method.varargs(varargs).build();
    }

    method.addModifiers(Modifier.STATIC);
    boolean isStatic = original.getModifiers().contains(Modifier.STATIC);
    String instanceParameter = null;
    if (!isStatic) {
      instanceParameter = uniqueName("moduleInstance", original);
      method.addParameter(instanceName, instanceParameter);
    }
    List<String> arguments = addParameters(method, original, memberType);
    CodeBlock target =
        isStatic
            ? CodeBlock.of("$T", ClassName.get(module))
            : CodeBlock.of("$L.get()", instanceParameter);
    method.addStatement(
        "return $L.$L($L)", target, original.getSimpleName(), String.join(", ", arguments));
    return method.varargs(varargs).build();
  }

  /**
   * Adds {@code executable}'s parameters, with their declaration and type-use annotations, to
   * {@code method}, and returns their names in order. Shared with the standalone wrapper builder.
   */
  static List<String> addParameters(
      MethodSpec.Builder method, ExecutableElement executable, ExecutableType memberType) {
    List<String> names = new ArrayList<>();
    List<? extends VariableElement> parameters = executable.getParameters();
    List<? extends TypeMirror> parameterTypes = memberType.getParameterTypes();
    for (int i = 0; i < parameters.size(); i++) {
      VariableElement parameter = parameters.get(i);
      String name = parameter.getSimpleName().toString();
      ParameterSpec.Builder spec =
          ParameterSpec.builder(
              withTypeAnnotations(parameterTypes.get(i), parameter.asType(), parameter), name);
      copyAnnotations(parameter).forEach(spec::addAnnotation);
      method.addParameter(spec.build());
      names.add(name);
    }
    return names;
  }

  /**
   * Returns {@code type} with the type-use annotations of {@code declared} (e.g. JSpecify's
   * {@code @Nullable}), which {@link TypeName#get(TypeMirror)} and {@code asMemberOf} drop. Those
   * already copied as declaration annotations of {@code element} are skipped, so an annotation that
   * targets both is not repeated.
   */
  private static TypeName withTypeAnnotations(
      TypeMirror type, TypeMirror declared, Element element) {
    List<AnnotationSpec> typeAnnotations = new ArrayList<>();
    for (AnnotationMirror mirror : declared.getAnnotationMirrors()) {
      boolean alsoOnElement =
          element.getAnnotationMirrors().stream()
              .anyMatch(m ->
                  m.getAnnotationType().toString().equals(mirror.getAnnotationType().toString()));
      if (!alsoOnElement) typeAnnotations.add(AnnotationSpec.get(mirror));
    }
    TypeName name = TypeName.get(type);
    return typeAnnotations.isEmpty() ? name : name.annotated(typeAnnotations);
  }

  private boolean isChecked(TypeMirror thrown) {
    return !types.isSubtype(thrown, elements.getTypeElement("java.lang.RuntimeException").asType())
        && !types.isSubtype(thrown, elements.getTypeElement("java.lang.Error").asType());
  }

  /**
   * Copies an element's annotations, except {@code @Override}, which a generated method without the
   * original supertype cannot carry. Shared with the standalone wrapper builder.
   */
  static List<AnnotationSpec> copyAnnotations(Element element) {
    List<AnnotationSpec> annotations = new ArrayList<>();
    for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
      TypeElement type = (TypeElement) mirror.getAnnotationType().asElement();
      if (type.getQualifiedName().contentEquals("java.lang.Override")) continue;
      annotations.add(AnnotationSpec.get(mirror));
    }
    return annotations;
  }

  private static String uniqueName(String base, ExecutableElement method) {
    Set<String> taken = new HashSet<>();
    method.getParameters().forEach(p -> taken.add(p.getSimpleName().toString()));
    String name = base;
    while (taken.contains(name)) name = name + "_";
    return name;
  }
}
