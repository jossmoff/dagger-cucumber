package dev.joss.dagger.cucumber.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Steps that verify scenario-scoped bindings reached through module inheritance (a superclass, a
 * generic superclass and an interface), and an unscoped module shared by the root and
 * scenario-scoped module trees.
 */
public final class InheritedScopeSteps {

  private final AtomicLong inheritedMethod;
  private final AtomicLong inheritedInclude;
  private final String greeting;
  private final AtomicLong generic;
  private final ScopedCounter secondary;
  private final ScopedCounter interfaceAlias;
  private final List<String> notes;

  @Inject
  public InheritedScopeSteps(
      @Named("inheritedMethod") AtomicLong inheritedMethod,
      @Named("inheritedInclude") AtomicLong inheritedInclude,
      @Named("greeting") String greeting,
      AtomicLong generic,
      @Named("secondary") ScopedCounter secondary,
      @Named("interfaceAlias") ScopedCounter interfaceAlias,
      List<String> notes) {
    this.inheritedMethod = inheritedMethod;
    this.inheritedInclude = inheritedInclude;
    this.greeting = greeting;
    this.generic = generic;
    this.secondary = secondary;
    this.interfaceAlias = interfaceAlias;
    this.notes = notes;
  }

  @When("I add the note {string}")
  public void iAddTheNote(String note) {
    notes.add(note);
  }

  @Then("the notes are {int} long")
  public void theNotesAre(int expected) {
    assertThat(notes).hasSize(expected);
  }

  @When("I increment the generic counter")
  public void iIncrementTheGenericCounter() {
    generic.incrementAndGet();
  }

  @Then("the generic counter is {int}")
  public void theGenericCounterIs(int expected) {
    assertThat(generic.get()).isEqualTo(expected);
  }

  @When("I increment the secondary counter")
  public void iIncrementTheSecondaryCounter() {
    secondary.increment();
  }

  @Then("the interface alias counter is {int}")
  public void theInterfaceAliasCounterIs(int expected) {
    assertThat(interfaceAlias.get()).isEqualTo(expected);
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
