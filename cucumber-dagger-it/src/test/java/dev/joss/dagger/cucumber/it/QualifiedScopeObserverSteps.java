package dev.joss.dagger.cucumber.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A second step class injecting qualified scoped bindings, to verify that they are shared across
 * step classes within a scenario, and that {@code @Binds} aliases and {@code javax.inject}
 * qualifiers resolve.
 */
public final class QualifiedScopeObserverSteps {

  private final ScopedCounter primary;
  private final ScopedCounter alias;
  private final AtomicInteger legacy;

  @Inject
  public QualifiedScopeObserverSteps(
      @Named("primary") ScopedCounter primary,
      @Named("alias") ScopedCounter alias,
      @javax.inject.Named("legacy") AtomicInteger legacy) {
    this.primary = primary;
    this.alias = alias;
    this.legacy = legacy;
  }

  @When("I increment the legacy counter")
  public void iIncrementTheLegacyCounter() {
    legacy.incrementAndGet();
  }

  @Then("the alias counter is {int}")
  public void theAliasCounterIs(int expected) {
    assertThat(alias.get()).isEqualTo(expected);
  }

  @Then("the legacy counter is {int}")
  public void theLegacyCounterIs(int expected) {
    assertThat(legacy.get()).isEqualTo(expected);
  }

  @Then("another step class sees the primary counter as {int}")
  public void anotherStepClassSeesThePrimaryCounterAs(int expected) {
    assertThat(primary.get()).isEqualTo(expected);
  }
}
