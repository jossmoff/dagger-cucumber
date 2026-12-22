package dev.joss.dagger.cucumber.it;

import dagger.Binds;
import dagger.Module;
import dagger.Provides;
import dagger.Subcomponent;
import dagger.assisted.Assisted;
import dagger.assisted.AssistedFactory;
import dagger.assisted.AssistedInject;
import dagger.multibindings.IntoSet;
import dev.joss.dagger.cucumber.api.ScenarioScope;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A single module that groups bindings by feature rather than by lifetime: it mixes
 * {@code @Singleton}, unscoped and {@code @ScenarioScope} bindings, so cucumber-dagger splits it
 * between the root and per-scenario components. It covers:
 *
 * <ul>
 *   <li>a constructor parameter ({@link AppConfig}) injected, with one module instance for the
 *       root-side instance bindings and a fresh one per scenario for the scenario-side ones;
 *   <li>instance and static {@code @Provides}, qualified and unqualified, on both sides;
 *   <li>an unscoped binding used by a singleton (stays on the root side) and one that depends on a
 *       scenario binding (moves to the scenario side);
 *   <li>{@code @IntoSet} contributions from both sides to one qualified set;
 *   <li>nested modules included from a mixed module: a pure-root one, a pure-scenario one, and an
 *       abstract mixed one with a scenario-scoped {@code @Binds};
 *   <li>an unscoped binding that needs the scenario only through an {@code @Inject} class, and one
 *       that consumes a set contributed only per scenario (both move to the scenario side), plus a
 *       consumer of a set the root also contributes to (it stays on the root; Dagger re-resolves it
 *       per scenario);
 *   <li>an included module with only unscoped bindings, one of which needs the per-scenario {@link
 *       Basket} (cucumber-dagger splits that module too);
 *   <li>{@code @Module(subcomponents = ...)} declarations: one kept on the root side, and one whose
 *       graph needs the per-scenario {@link Basket}, declared per scenario;
 *   <li>an unscoped binding that needs the scenario only through an {@code @AssistedFactory}.
 * </ul>
 */
@Module(
    includes = {
      MixedScopeModule.RootOnly.class,
      MixedScopeModule.ScenarioOnly.class,
      MixedScopeModule.MixedBinds.class,
      MixedScopeModule.ReceiptLines.class
    },
    subcomponents = {MixedScopeModule.Child.class, MixedScopeModule.BasketChild.class})
public final class MixedScopeModule {

  private final AppConfig appConfig;

  MixedScopeModule(AppConfig appConfig) {
    this.appConfig = appConfig;
  }

  @Provides
  @Singleton
  Registry provideRegistry(@Named("mixedPrefix") String prefix) {
    return new Registry(prefix, appConfig, this);
  }

  @Provides
  @Named("mixedPrefix")
  static String providePrefix() {
    return "mixed";
  }

  @Provides
  @ScenarioScope
  Basket provideBasket() {
    return new Basket(appConfig, this);
  }

  @Provides
  @ScenarioScope
  @Named("mixedSecondary")
  static Basket provideSecondaryBasket(AppConfig appConfig) {
    return new Basket(appConfig, null);
  }

  @Provides
  @Named("mixedLabel")
  static String provideLabel(LabelFactory factory) {
    return factory.create("items:").describe();
  }

  @Provides
  static Receipt provideReceipt(Basket basket, Registry registry) {
    return new Receipt(basket, registry);
  }

  @Provides
  static Summary provideSummary(BasketReader reader) {
    return new Summary(reader);
  }

  @Provides
  @IntoSet
  @ScenarioScope
  @Named("mixedScenarioOnlyTags")
  static String provideScenarioOnlyTag() {
    return "only";
  }

  @Provides
  @Named("mixedScenarioOnlyTagCount")
  static Integer provideScenarioOnlyTagCount(@Named("mixedScenarioOnlyTags") Set<String> tags) {
    return tags.size();
  }

  @Provides
  @Named("mixedTagCount")
  static Integer provideTagCount(@Named("mixedTags") Set<String> tags) {
    return tags.size();
  }

  @Provides
  @IntoSet
  @Singleton
  @Named("mixedTags")
  static String provideRootTag() {
    return "root";
  }

  @Provides
  @IntoSet
  @ScenarioScope
  @Named("mixedTags")
  static String provideScenarioTag() {
    return "scenario";
  }

  /** Root-only module included by the mixed module; installed on the root component unchanged. */
  @Module
  public static final class RootOnly {
    @Provides
    @Singleton
    @Named("mixedRootOnly")
    static String provideRootOnly() {
      return "root-only";
    }
  }

  /**
   * Included by the mixed module and declares only an unscoped binding, but that binding needs the
   * per-scenario {@link Basket}, so cucumber-dagger splits this module as well.
   */
  @Module
  public static final class ReceiptLines {
    @Provides
    @Named("mixedReceiptLines")
    static Integer provideReceiptLines(Basket basket) {
      return basket.items();
    }
  }

  /** Scenario-only module included by the mixed module; installed in the subcomponent unchanged. */
  @Module
  public static final class ScenarioOnly {
    @Provides
    @ScenarioScope
    @Named("mixedScenarioOnly")
    static AtomicInteger provideScenarioOnly() {
      return new AtomicInteger();
    }
  }

  /** An abstract mixed module: a scenario-scoped {@code @Binds} next to a singleton. */
  @Module
  public abstract static class MixedBinds {
    @Binds
    @ScenarioScope
    @Named("mixedAlias")
    abstract Basket bindAlias(Basket basket);

    @Provides
    @Singleton
    @Named("mixedBindsName")
    static String provideBindsName() {
      return "binds";
    }
  }

  /** Singleton built from the module instance's constructor argument. */
  public record Registry(String prefix, AppConfig appConfig, MixedScopeModule module) {}

  /** Per-scenario mutable basket. */
  public static final class Basket {
    private final AppConfig appConfig;
    private final MixedScopeModule module;
    private int items;

    Basket(AppConfig appConfig, MixedScopeModule module) {
      this.appConfig = appConfig;
      this.module = module;
    }

    MixedScopeModule module() {
      return module;
    }

    void add() {
      items++;
    }

    int items() {
      return items;
    }

    AppConfig appConfig() {
      return appConfig;
    }
  }

  /** Unscoped {@code @Inject} class that needs the per-scenario {@link Basket}. */
  public static final class BasketReader {
    private final Basket basket;

    @Inject
    BasketReader(Basket basket) {
      this.basket = basket;
    }

    int items() {
      return basket.items();
    }
  }

  /**
   * Unscoped, and needs the scenario only through {@link BasketReader}'s {@code @Inject}
   * constructor, so it must be placed per scenario.
   */
  public record Summary(BasketReader reader) {}

  /** A user subcomponent declared by the mixed module; its builder must stay injectable. */
  @Subcomponent
  public interface Child {
    @Named("mixedPrefix")
    String prefix();

    /** Builder for {@link Child}. */
    @Subcomponent.Builder
    interface Builder {
      Child build();
    }
  }

  /** A user subcomponent whose graph needs the per-scenario {@link Basket}. */
  @Subcomponent
  public interface BasketChild {
    Basket basket();

    /** Builder for {@link BasketChild}. */
    @Subcomponent.Builder
    interface Builder {
      BasketChild build();
    }
  }

  /** Created by {@link LabelFactory}; needs the per-scenario {@link Basket}. */
  public static final class Label {
    private final Basket basket;
    private final String prefix;

    @AssistedInject
    Label(Basket basket, @Assisted String prefix) {
      this.basket = basket;
      this.prefix = prefix;
    }

    String describe() {
      return prefix + basket.items();
    }
  }

  /** Assisted factory for {@link Label}. */
  @AssistedFactory
  public interface LabelFactory {
    Label create(String prefix);
  }

  /** Unscoped, but depends on the per-scenario {@link Basket}, so it is placed per scenario. */
  public record Receipt(Basket basket, Registry registry) {}
}
