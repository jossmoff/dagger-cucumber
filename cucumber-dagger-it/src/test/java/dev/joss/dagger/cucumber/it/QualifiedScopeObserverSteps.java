package dev.joss.dagger.cucumber.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import jakarta.inject.Inject;
import jakarta.inject.Named;

/**
 * A second step class injecting {@code @Named("primary")} to verify that a qualified scoped binding
 * is shared across step classes within a scenario.
 */
public final class QualifiedScopeObserverSteps {

  private final ScopedCounter primary;

  @Inject
  public QualifiedScopeObserverSteps(@Named("primary") ScopedCounter primary) {
    this.primary = primary;
  }

  @Then("another step class sees the primary counter as {int}")
  public void anotherStepClassSeesThePrimaryCounterAs(int expected) {
    assertThat(primary.get()).isEqualTo(expected);
  }
}
