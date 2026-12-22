Feature: Qualified @ScenarioScope bindings

  # @Named and custom @Qualifier bindings of the same type are distinct per-scenario instances,
  # shared across step classes within a scenario, and independent of the unqualified binding.

  Scenario: Qualified bindings of the same type are independent
    When I increment the primary counter
    And I increment the primary counter
    And I increment the audit counter
    Then the primary counter is 2
    And the secondary counter is 0
    And the audit counter is 1
    And the scoped counter is 0

  Scenario: A qualified binding is shared across step classes within a scenario
    When I increment the primary counter
    Then another step class sees the primary counter as 1

  Scenario: Qualified bindings are fresh for each scenario
    Then the primary counter is 0
    And the secondary counter is 0
    And the audit counter is 0
