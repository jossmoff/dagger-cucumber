Feature: Modules that mix @ScenarioScope with other scopes

  # MixedScopeModule declares @Singleton, unscoped and @ScenarioScope bindings in one module.
  # cucumber-dagger splits it between the root and per-scenario components automatically.

  Scenario: Root-side bindings of a mixed module are shared across scenarios
    Then the mixed module's instances were created with the root app config
    And the mixed registry is the same in every scenario
    And the mixed module's per-scenario bindings use a module instance of their own

  Scenario: Scenario-side bindings of a mixed module are shared within a scenario
    When I add an item to the mixed basket
    Then the mixed basket has 1 item
    And the mixed alias basket has 1 item
    And the mixed receipt shows 1 item
    And the mixed summary shows 1 item
    And the mixed receipt lines are 1
    And the mixed label is "items:1"
    And the secondary mixed basket has 0 items

  Scenario: Scenario-side bindings of a mixed module are fresh for each scenario
    Then the mixed basket has 0 items
    And the mixed alias basket has 0 items
    And the mixed registry is the same in every scenario
    And the mixed module's per-scenario bindings use a module instance of their own

  Scenario: Multibinding contributions from both sides are merged per scenario
    Then the mixed tags are "root" and "scenario"
    And the mixed tag count is 2
    And the scenario-only tag count is 1

  Scenario: A subcomponent declared by a mixed module stays injectable
    Then the mixed module's subcomponent can be built
    And the mixed module's per-scenario subcomponent sees the scenario basket

  Scenario: Modules included by a mixed module keep their own placement
    When I increment the scenario-only counter
    Then the scenario-only counter is 1
    And the nested mixed bindings resolve

  Scenario: Modules included by a mixed module are fresh for each scenario
    Then the scenario-only counter is 0
