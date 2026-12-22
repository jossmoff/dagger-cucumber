package dev.joss.dagger.cucumber.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Steps that verify the bindings of {@link MixedScopeModule}, which mixes scopes in one module. */
public final class MixedScopeSteps {

  /** The registry seen by the first scenario, to check it is shared by every scenario. */
  private static final AtomicReference<MixedScopeModule.Registry> FIRST_REGISTRY =
      new AtomicReference<>();

  /** Module instances seen by scenario-side bindings, to check each scenario gets its own. */
  private static final Set<MixedScopeModule> SCENARIO_MODULES =
      java.util.concurrent.ConcurrentHashMap.newKeySet();

  private final MixedScopeModule.Registry registry;
  private final MixedScopeModule.Basket basket;
  private final MixedScopeModule.Basket secondary;
  private final MixedScopeModule.Basket alias;
  private final MixedScopeModule.Receipt receipt;
  private final Set<String> tags;
  private final String rootOnly;
  private final AtomicInteger scenarioOnly;
  private final String bindsName;
  private final AppConfig appConfig;
  private final MixedScopeModule.Summary summary;
  private final int tagCount;
  private final MixedScopeModule.Child.Builder childBuilder;
  private final int scenarioOnlyTagCount;
  private final jakarta.inject.Provider<Integer> receiptLines;
  private final MixedScopeModule.BasketChild.Builder basketChildBuilder;
  private final jakarta.inject.Provider<String> label;

  @Inject
  public MixedScopeSteps(
      MixedScopeModule.Registry registry,
      MixedScopeModule.Basket basket,
      @Named("mixedSecondary") MixedScopeModule.Basket secondary,
      @Named("mixedAlias") MixedScopeModule.Basket alias,
      MixedScopeModule.Receipt receipt,
      @Named("mixedTags") Set<String> tags,
      @Named("mixedRootOnly") String rootOnly,
      @Named("mixedScenarioOnly") AtomicInteger scenarioOnly,
      @Named("mixedBindsName") String bindsName,
      AppConfig appConfig,
      MixedScopeModule.Summary summary,
      @Named("mixedTagCount") Integer tagCount,
      MixedScopeModule.Child.Builder childBuilder,
      @Named("mixedScenarioOnlyTagCount") Integer scenarioOnlyTagCount,
      @Named("mixedReceiptLines") jakarta.inject.Provider<Integer> receiptLines,
      MixedScopeModule.BasketChild.Builder basketChildBuilder,
      @Named("mixedLabel") jakarta.inject.Provider<String> label) {
    this.registry = registry;
    this.basket = basket;
    this.secondary = secondary;
    this.alias = alias;
    this.receipt = receipt;
    this.tags = tags;
    this.rootOnly = rootOnly;
    this.scenarioOnly = scenarioOnly;
    this.bindsName = bindsName;
    this.appConfig = appConfig;
    this.summary = summary;
    this.tagCount = tagCount;
    this.childBuilder = childBuilder;
    this.scenarioOnlyTagCount = scenarioOnlyTagCount;
    this.receiptLines = receiptLines;
    this.basketChildBuilder = basketChildBuilder;
    this.label = label;
  }

  @Then("the mixed module's per-scenario subcomponent sees the scenario basket")
  public void thePerScenarioSubcomponentSeesTheScenarioBasket() {
    assertThat(basketChildBuilder.build().basket()).isSameAs(basket);
  }

  @Then("the mixed label is {string}")
  public void theMixedLabelIs(String expected) {
    assertThat(label.get()).isEqualTo(expected);
  }

  @Then("the scenario-only tag count is {int}")
  public void theScenarioOnlyTagCountIs(int expected) {
    assertThat(scenarioOnlyTagCount).isEqualTo(expected);
  }

  @Then("the mixed receipt lines are {int}")
  public void theMixedReceiptLinesAre(int expected) {
    assertThat(receiptLines.get()).isEqualTo(expected);
  }

  @Then("the mixed summary shows {int} item(s)")
  public void theMixedSummaryShows(int expected) {
    assertThat(summary.reader().items()).isEqualTo(expected);
  }

  @Then("the mixed tag count is {int}")
  public void theMixedTagCountIs(int expected) {
    assertThat(tagCount).isEqualTo(expected);
  }

  @Then("the mixed module's subcomponent can be built")
  public void theMixedModulesSubcomponentCanBeBuilt() {
    assertThat(childBuilder.build().prefix()).isEqualTo("mixed");
  }

  @When("I add an item to the mixed basket")
  public void iAddAnItemToTheMixedBasket() {
    basket.add();
  }

  @When("I increment the scenario-only counter")
  public void iIncrementTheScenarioOnlyCounter() {
    scenarioOnly.incrementAndGet();
  }

  @Then("the mixed basket has {int} item(s)")
  public void theMixedBasketHas(int expected) {
    assertThat(basket.items()).isEqualTo(expected);
  }

  @Then("the mixed alias basket has {int} item(s)")
  public void theMixedAliasBasketHas(int expected) {
    assertThat(alias.items()).isEqualTo(expected);
  }

  @Then("the secondary mixed basket has {int} item(s)")
  public void theSecondaryMixedBasketHas(int expected) {
    assertThat(secondary.items()).isEqualTo(expected);
  }

  @Then("the mixed receipt shows {int} item(s)")
  public void theMixedReceiptShows(int expected) {
    assertThat(receipt.basket().items()).isEqualTo(expected);
    assertThat(receipt.registry()).isSameAs(registry);
  }

  @Then("the scenario-only counter is {int}")
  public void theScenarioOnlyCounterIs(int expected) {
    assertThat(scenarioOnly.get()).isEqualTo(expected);
  }

  @Then("the mixed module's instances were created with the root app config")
  public void theMixedModulesInstancesWereCreatedWithTheRootAppConfig() {
    assertThat(registry.appConfig()).isSameAs(appConfig);
    assertThat(basket.appConfig()).isSameAs(appConfig);
    assertThat(registry.prefix()).isEqualTo("mixed");
  }

  @Then("the mixed module's per-scenario bindings use a module instance of their own")
  public void thePerScenarioBindingsUseAModuleInstanceOfTheirOwn() {
    assertThat(basket.module()).isNotNull().isNotSameAs(registry.module());
    assertThat(SCENARIO_MODULES.add(basket.module())).isTrue();
  }

  @Then("the mixed registry is the same in every scenario")
  public void theMixedRegistryIsTheSameInEveryScenario() {
    FIRST_REGISTRY.compareAndSet(null, registry);
    assertThat(registry).isSameAs(FIRST_REGISTRY.get());
  }

  @Then("the mixed tags are {string} and {string}")
  public void theMixedTagsAre(String first, String second) {
    assertThat(tags).containsExactlyInAnyOrder(first, second);
  }

  @Then("the nested mixed bindings resolve")
  public void theNestedMixedBindingsResolve() {
    assertThat(rootOnly).isEqualTo("root-only");
    assertThat(bindsName).isEqualTo("binds");
  }
}
