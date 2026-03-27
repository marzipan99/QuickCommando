package me.marzipan.quickcommando;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Registers the /cmd client-side command and bridges aliases to real server commands.
 */
public final class QuickCommandoClientMod implements ClientModInitializer {
    static final Logger LOGGER = LogUtils.getLogger();

    private final AliasService aliasService = new AliasService(new AliasConfigManager());
    private boolean commandoMode = false;
    private final String modVersion = FabricLoader.getInstance()
        .getModContainer("quickcommando")
        .map(container -> container.getMetadata().getVersion().getFriendlyString())
        .orElse("unknown");
    private static final long OVERRIDE_TIMEOUT_MS = 30_000L;
    private final Map<String, PendingOverride> pendingOverrides = new HashMap<>();

    @Override
    public void onInitializeClient() {
        int loaded = aliasService.reloadFromDisk();
        LOGGER.info("QuickCommando client started with {} alias(es).", loaded);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(buildRootCommand());
            dispatcher.register(buildCreateShortcut("cmdc"));
            dispatcher.register(buildCreateShortcut("cmdcreate"));
            dispatcher.register(buildDeleteShortcut("cmdd", true));
            dispatcher.register(buildDeleteShortcut("cmddelete", true));
            dispatcher.register(buildReloadCommand("cmdreload"));
            dispatcher.register(buildListCommand("cmdlist"));
            dispatcher.register(buildCommandoToggleCommand("cmdo"));
            dispatcher.register(buildVersionCommand("cmdversion"));
        });
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildRootCommand() {
        return ClientCommandManager.literal("cmd")
            .executes(ctx -> {
                sendFeedback(ctx.getSource(), Formatting.YELLOW,
                    "使い方: /cmd <alias> [args...]",
                    "任務だ。/cmd <alias> [args...] を叩け。");
                return 1;
            })
            .then(ClientCommandManager.argument("alias", StringArgumentType.word())
                .suggests(this::suggestAliases)
                .then(ClientCommandManager.argument("args", StringArgumentType.greedyString())
                    .executes(this::executeAliasWithArgs))
                .executes(this::executeAlias));
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildCreateShortcut(String literalName) {
        return ClientCommandManager.literal(literalName)
            .then(ClientCommandManager.argument("alias", StringArgumentType.word())
                .then(ClientCommandManager.argument("command", StringArgumentType.greedyString())
                    .executes(this::handleCreate)))
            .executes(ctx -> {
                sendFeedback(ctx.getSource(), Formatting.YELLOW,
                    "使い方: /" + literalName + " <alias> <command...>",
                    "弾を込めろ。/" + literalName + " <alias> <command...>");
                return 1;
            });
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildDeleteShortcut(String literalName, boolean withSuggestions) {
        var aliasArg = ClientCommandManager.argument("alias", StringArgumentType.word());
        if (withSuggestions) {
            aliasArg = aliasArg.suggests(this::suggestAliases);
        }

        return ClientCommandManager.literal(literalName)
            .then(aliasArg.executes(this::handleDelete))
            .executes(ctx -> {
                sendFeedback(ctx.getSource(), Formatting.YELLOW,
                    "使い方: /" + literalName + " <alias>",
                    "名前を言え。/" + literalName + " <alias>");
                return 1;
            });
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildListCommand(String literalName) {
        return ClientCommandManager.literal(literalName)
            .executes(ctx -> {
            var definitions = aliasService.aliasDefinitions();
            if (definitions.isEmpty()) {
                sendFeedback(ctx.getSource(), Formatting.YELLOW,
                    "登録されているエイリアスはありません。",
                    "空っぽだ。準備してから来い。");
                return 0;
            }

            sendFeedback(ctx.getSource(), Formatting.AQUA,
                "登録済みエイリアス (" + definitions.size() + ")",
                "武器庫をチェックしろ (" + definitions.size() + ")");
            for (AliasDefinition def : definitions) {
                String body = def.definitionText();
                sendFeedback(ctx.getSource(), Formatting.GRAY,
                    "- " + def.displayName() + " → " + body,
                    "- " + def.displayName() + " → " + body);
            }
            return definitions.size();
        });
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildReloadCommand(String literalName) {
        return ClientCommandManager.literal(literalName)
            .executes(ctx -> {
                int count = aliasService.reloadFromDisk();
                sendFeedback(ctx.getSource(), Formatting.GREEN,
                    "設定を再読み込みしました: " + count + " 件のエイリアス。",
                    "エイリアス、リロード完了だ。");
                return count;
            });
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildCommandoToggleCommand(String literalName) {
        return ClientCommandManager.literal(literalName)
            .executes(ctx -> toggleCommandoMode(ctx, null))
            .then(ClientCommandManager.argument("state", StringArgumentType.word())
                .suggests((context, builder) -> {
                    builder.suggest("on");
                    builder.suggest("off");
                    return builder.buildFuture();
                })
                .executes(ctx -> toggleCommandoMode(ctx, StringArgumentType.getString(ctx, "state"))));
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> buildVersionCommand(String literalName) {
        return ClientCommandManager.literal(literalName)
            .executes(ctx -> {
                sendFeedback(ctx.getSource(), Formatting.AQUA,
                    "QuickCommando バージョン: " + modVersion,
                    "QuickCommando v" + modVersion + " ...I'll be back.");
                return 1;
            });
    }

    private int toggleCommandoMode(CommandContext<FabricClientCommandSource> context, String requestedState) {
        boolean newValue;
        if (requestedState == null) {
            newValue = !commandoMode;
        } else if ("on".equalsIgnoreCase(requestedState)) {
            newValue = true;
        } else if ("off".equalsIgnoreCase(requestedState)) {
            newValue = false;
        } else {
            error(context.getSource(),
                "on か off を指定してください。",
                "命令は on/off だ。わかったか？");
            return 0;
        }

        commandoMode = newValue;
        if (commandoMode) {
            sendFeedback(context.getSource(), Formatting.GREEN,
                "コマンドーモードをONにしました。",
                "セリフを装填した。");
        } else {
            sendFeedback(context.getSource(), Formatting.GREEN,
                "コマンドーモードをOFFにしました。",
                "冗談は終わりだ。通常モードに戻る。");
        }
        return 1;
    }

    private int handleCreate(CommandContext<FabricClientCommandSource> context) {
        String aliasName = StringArgumentType.getString(context, "alias");
        String commandBody = StringArgumentType.getString(context, "command");
        String trimmedCommand = commandBody.trim();
        if (trimmedCommand.isEmpty()) {
            error(context.getSource(),
                "コマンド部分が空です。",
                "命令が足りない。“入れ忘れるな”って言っただろう？");
            return 0;
        }
        String normalizedAlias = aliasName.toLowerCase(Locale.ROOT);
        AliasDefinition existing = aliasService.resolve(aliasName);
        if (existing != null && !existing.definitionText().equals(trimmedCommand)) {
            PendingOverride pending = pendingOverrides.get(normalizedAlias);
            if (pending != null && pending.matches(trimmedCommand)) {
                pendingOverrides.remove(normalizedAlias);
            } else {
                pendingOverrides.put(normalizedAlias, new PendingOverride(trimmedCommand));
                sendFeedback(context.getSource(), Formatting.YELLOW,
                    "エイリアス '" + aliasName + "' は既に存在します。同じコマンドをもう一度実行すると上書きします。",
                    "まだ撃つな。同じ命令をもう一度送ってからだ。");
                return 0;
            }
        } else {
            pendingOverrides.remove(normalizedAlias);
        }
        try {
            AliasService.AliasUpdateResult result = aliasService.createOrUpdate(aliasName, trimmedCommand);
            String action = result.replaced() ? "更新" : "作成";
            String commandoMessage = result.replaced()
                ? "整備完了だ。/cmd " + result.definition().displayName() + " → " + result.definition().definitionText()
                : "こいつを使え。/cmd " + result.definition().displayName() + " → " + result.definition().definitionText();
            sendFeedback(context.getSource(), Formatting.GREEN,
                action + "しました: /cmd " + result.definition().displayName() + " → " + result.definition().definitionText(),
                commandoMessage);
            return 1;
        } catch (IllegalArgumentException ex) {
            error(context.getSource(), ex.getMessage(), ex.getMessage());
            return 0;
        }
    }

    private int handleDelete(CommandContext<FabricClientCommandSource> context) {
        String aliasName = StringArgumentType.getString(context, "alias");
        boolean deleted = aliasService.delete(aliasName);
        if (deleted) {
            sendFeedback(context.getSource(), Formatting.GREEN,
                "削除しました: " + aliasName,
                "お前は最後に消すと約束したな...あれは嘘だ (" + aliasName + ")");
            return 1;
        }

        error(context.getSource(),
            "エイリアス '" + aliasName + "' は存在しません。",
            "残念だったなぁ、未知のエイリアスだよ ('" + aliasName + "')");
        return 0;
    }

    private int executeAlias(CommandContext<FabricClientCommandSource> context) {
        return runAlias(context, "");
    }

    private int executeAliasWithArgs(CommandContext<FabricClientCommandSource> context) {
        String extra = StringArgumentType.getString(context, "args");
        return runAlias(context, extra);
    }

    private int runAlias(CommandContext<FabricClientCommandSource> context, String extraArgs) {
        String aliasInput = StringArgumentType.getString(context, "alias");
        AliasDefinition definition = aliasService.resolve(aliasInput);
        if (definition == null) {
            error(context.getSource(),
                "エイリアス '" + aliasInput + "' は存在しません。",
                "残念だったなぁ、未知のエイリアスだよ (" + aliasInput + ")");
            return 0;
        }

        ClientPlayerEntity player = context.getSource().getPlayer();
        if (player == null || player.networkHandler == null) {
            error(context.getSource(),
                "プレイヤーが見つかりません。",
                "この作戦には俺が必要だ。ログインしてこい。");
            return 0;
        }

        var plan = aliasService.buildExecutionPlan(definition, extraArgs);
        if (plan.isEmpty()) {
            error(context.getSource(),
                "コマンドが設定されていません。",
                "弾が入ってないぞ。");
            return 0;
        }
        for (String commandToSend : plan) {
            if (commandToSend.startsWith("/")) {
                String withoutSlash = commandToSend.substring(1);
                if (withoutSlash.isEmpty()) {
                    error(context.getSource(),
                        "送信するコマンドが空です。",
                        "弾丸が抜かれてる。入れ直せ。");
                    return 0;
                }
                player.networkHandler.sendChatCommand(withoutSlash);
            } else {
                player.networkHandler.sendChatMessage(commandToSend);
            }

            sendFeedback(context.getSource(), Formatting.GRAY,
                "送信: " + commandToSend,
                "発射: " + commandToSend);
        }
        return 1;
    }

    private CompletableFuture<Suggestions> suggestAliases(CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        for (String name : aliasService.aliasNames()) {
            if (name.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(name);
            }
        }
        return builder.buildFuture();
    }

    private void sendFeedback(FabricClientCommandSource source, Formatting color, String normal, String commando) {
        source.sendFeedback(Text.literal(formatMessage(normal, commando)).formatted(color));
    }

    private void sendFeedback(CommandContext<FabricClientCommandSource> context, Formatting color, String normal, String commando) {
        sendFeedback(context.getSource(), color, normal, commando);
    }

    private void error(FabricClientCommandSource source, String normal, String commando) {
        source.sendError(Text.literal(formatMessage(normal, commando)).formatted(Formatting.RED));
    }

    private String formatMessage(String normal, String commando) {
        String chosen = commandoMode ? commando : normal;
        if (chosen == null || chosen.isBlank()) {
            chosen = commandoMode ? normal : commando;
        }
        if (chosen == null) {
            chosen = "";
        }
        return "[CMD] " + chosen;
    }

    private static final class PendingOverride {
        private final String command;
        private final long createdAt;

        PendingOverride(String command) {
            this.command = command;
            this.createdAt = System.currentTimeMillis();
        }

        boolean matches(String otherCommand) {
            return System.currentTimeMillis() - createdAt <= OVERRIDE_TIMEOUT_MS
                && command.equals(otherCommand);
        }
    }
}
