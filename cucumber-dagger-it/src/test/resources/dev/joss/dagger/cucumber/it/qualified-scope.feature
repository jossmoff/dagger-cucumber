Feature: Qualified @ScenarioScope bindings

  # @Named (jakarta and javax) and custom @Qualifier bindings of the same type are distinct
  # per-scenario instances, shared across step classes within a scenario, and independent of the
  # unqualified binding. Covers @Provides and @Binds, in listed and included modules.

  Scenario: Qualified bindings of the same type are independent
    When I increment the primary counter
    And I increment the primary counter
    And I increment the audit counter
    Then the primary counter is 2
    And the secondary counter is 0
    And the audit counter is 1
    And the legacy counter is 0
    And the scoped counter is 0

  Scenario: A qualified @Binds alias shares the instance it binds
    When I increment the audit counter
    Then the alias counter is 1

  Scenario: A javax-qualified binding in an included module is scenario-scoped
    When I increment the legacy counter
    Then the legacy counter is 1

  Scenario: A qualified binding is shared across step classes within a scenario
    When I increment the primary counter
    Then another step class sees the primary counter as 1

  Scenario: Bindings reached through a module superclass are scenario-scoped
    When I increment the inherited counters
    Then the inherited counters are 1

  Scenario: A binding inherited from a generic superclass is scenario-scoped
    When I increment the generic counter
    Then the generic counter is 1

  Scenario: A parameterized binding inherited from a generic superclass is scenario-scoped
    When I add the note "first"
    Then the notes are 1 long

  Scenario: A @Binds inherited from an interface is scenario-scoped
    When I increment the secondary counter
    Then the interface alias counter is 1

  Scenario: An unscoped module shared by root and scenario-scoped modules resolves
    Then the shared greeting is "hello"

  Scenario: Qualified bindings are fresh for each scenario
    Then the primary counter is 0
    And the secondary counter is 0
    And the audit counter is 0
    And the alias counter is 0
    And the legacy counter is 0
    And the inherited counters are 0
    And the generic counter is 0
    And the interface alias counter is 0
    And the notes are 0 long
