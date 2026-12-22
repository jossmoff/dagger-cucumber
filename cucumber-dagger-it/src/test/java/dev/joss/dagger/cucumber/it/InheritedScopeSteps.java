package dev.joss.dagger.cucumber.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Steps that verify scenario-scoped bindings reached through a module superclass, and an unscoped
 * module shared by the root and scenario-scoped module trees.
 */
public final class InheritedScopeSteps {

  private final AtomicLong inheritedMethod;
  private final AtomicLong inheritedInclude;
  private final String greeting;

  @Inject
  public InheritedScopeSteps(
      @Named("inheritedMethod") AtomicLong inheritedMethod,
      @Named("inheritedInclude") AtomicLong inheritedInclude,
      @Named("greeting") String greeting) {
    this.inheritedMethod = inheritedMethod;
    this.inheritedInclude = inheritedInclude;
    this.greeting = greeting;
  }

  @When("I increment the inherited counters")
  public void iIncrementTheInheritedCounters() {
    inheritedMethod.incrementAndGet();
    inheritedInclude.incrementAndGet();
  }

  @Then("the inherited counters are {int}")
  public void theInheritedCountersAre(int expected) {
    assertThat(inheritedMethod.get()).isEqualTo(expected);
    assertThat(inheritedInclude.get()).isEqualTo(expected);
  }

  @Then("the shared greeting is {string}")
  public void theSharedGreetingIs(String expected) {
    assertThat(greeting).isEqualTo(expected);
  }
}
