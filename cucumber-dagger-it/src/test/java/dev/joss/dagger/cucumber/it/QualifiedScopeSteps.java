package dev.joss.dagger.cucumber.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import jakarta.inject.Inject;
import jakarta.inject.Named;

/**
 * Steps that verify qualified {@code @ScenarioScope} bindings are injected into step-definition
 * constructors and remain independent of each other.
 */
public final class QualifiedScopeSteps {

  private final ScopedCounter primary;
  private final ScopedCounter secondary;
  private final ScopedCounter audit;

  @Inject
  public QualifiedScopeSteps(
      @Named("primary") ScopedCounter primary,
      @Named("secondary") ScopedCounter secondary,
      @Audit ScopedCounter audit) {
    this.primary = primary;
    this.secondary = secondary;
    this.audit = audit;
  }

  @When("I increment the primary counter")
  public void iIncrementThePrimaryCounter() {
    primary.increment();
  }

  @When("I increment the audit counter")
  public void iIncrementTheAuditCounter() {
    audit.increment();
  }

  @Then("the primary counter is {int}")
  public void thePrimaryCounterIs(int expected) {
    assertThat(primary.get()).isEqualTo(expected);
  }

  @Then("the secondary counter is {int}")
  public void theSecondaryCounterIs(int expected) {
    assertThat(secondary.get()).isEqualTo(expected);
  }

  @Then("the audit counter is {int}")
  public void theAuditCounterIs(int expected) {
    assertThat(audit.get()).isEqualTo(expected);
  }
}
