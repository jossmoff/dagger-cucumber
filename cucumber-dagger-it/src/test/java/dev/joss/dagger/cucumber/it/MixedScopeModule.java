package dev.joss.dagger.cucumber.it;

import dagger.Binds;
import dagger.Module;
import dagger.Provides;
import dagger.Subcomponent;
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
 *   <li>a constructor parameter ({@link AppConfig}) injected from the root component, with the
 *       module created once and shared by both halves;
 *   <li>instance and static {@code @Provides}, qualified and unqualified, on both sides;
 *   <li>an unscoped binding used by a singleton (stays on the root side) and one that depends on a
 *       scenario binding (moves to the scenario side);
 *   <li>{@code @IntoSet} contributions from both sides to one qualified set;
 *   <li>nested modules included from a mixed module: a pure-root one, a pure-scenario one, and an
 *       abstract mixed one with a scenario-scoped {@code @Binds};
 *   <li>an unscoped binding that needs the scenario only through an {@code @Inject} class, and one
 *       that consumes a set with per-scenario contributions (both move to the scenario side);
 *   <li>a {@code @Module(subcomponents = ...)} declaration, kept on the root side.
 * </ul>
 */
@Module(
    includes = {
      MixedScopeModule.RootOnly.class,
      MixedScopeModule.ScenarioOnly.class,
      MixedScopeModule.MixedBinds.class
    },
    subcomponents = MixedScopeModule.Child.class)
public final class MixedScopeModule {

  /** Number of times this module has been constructed in the current JVM. */
  static final AtomicInteger CONSTRUCTIONS = new AtomicInteger();

  private final AppConfig appConfig;

  MixedScopeModule(AppConfig appConfig) {
    this.appConfig = appConfig;
    CONSTRUCTIONS.incrementAndGet();
  }

  @Provides
  @Singleton
  Registry provideRegistry(@Named("mixedPrefix") String prefix) {
    return new Registry(prefix, appConfig);
  }

  @Provides
  @Named("mixedPrefix")
  static String providePrefix() {
    return "mixed";
  }

  @Provides
  @ScenarioScope
  Basket provideBasket() {
    return new Basket(appConfig);
  }

  @Provides
  @ScenarioScope
  @Named("mixedSecondary")
  static Basket provideSecondaryBasket(AppConfig appConfig) {
    return new Basket(appConfig);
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
  public record Registry(String prefix, AppConfig appConfig) {}

  /** Per-scenario mutable basket. */
  public static final class Basket {
    private final AppConfig appConfig;
    private int items;

    Basket(AppConfig appConfig) {
      this.appConfig = appConfig;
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

  /** Unscoped, but depends on the per-scenario {@link Basket}, so it is placed per scenario. */
  public record Receipt(Basket basket, Registry registry) {}
}
