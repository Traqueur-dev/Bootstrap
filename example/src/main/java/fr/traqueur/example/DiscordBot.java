package fr.traqueur.example;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.GatewayIntent;

/**
 * Example Discord bot. It is an ordinary application: a main method, JDA types used directly,
 * no reference to Bootstrap. The launcher downloads JDA before calling {@link #main(String[])}.
 */
public final class DiscordBot extends ListenerAdapter {

    private DiscordBot() {
    }

    /**
     * Starts the bot: a plain main method, invoked by the launcher once JDA is on the class path.
     *
     * @param args the bot token, or none to read {@code DISCORD_TOKEN}
     * @throws InterruptedException if interrupted while connecting
     */
    public static void main(String[] args) throws InterruptedException {
        String token = args.length > 0 ? args[0] : System.getenv("DISCORD_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("Usage: java -jar example-bootstrap.jar <token>  (or set DISCORD_TOKEN)");
            System.exit(1);
        }

        JDA jda = JDABuilder.createDefault(token)
                .enableIntents(GatewayIntent.MESSAGE_CONTENT)
                .setActivity(Activity.playing("with Bootstrap"))
                .addEventListeners(new DiscordBot())
                .build();
        jda.awaitReady();
        System.out.println("[Bot] Logged in as " + jda.getSelfUser().getName());
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) {
            return;
        }
        String message = event.getMessage().getContentRaw();
        if (message.equalsIgnoreCase("!ping")) {
            event.getChannel().sendMessage("Pong!").queue();
        } else if (message.equalsIgnoreCase("!info")) {
            event.getChannel().sendMessage("JDA was downloaded and verified by Bootstrap on first launch.").queue();
        }
    }
}
