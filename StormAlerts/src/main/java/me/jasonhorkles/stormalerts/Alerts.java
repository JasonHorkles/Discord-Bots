package me.jasonhorkles.stormalerts;

import static me.jasonhorkles.stormalerts.utils.ChannelUtils.alertChannel;

import com.github.difflib.text.DiffRow;
import com.github.difflib.text.DiffRowGenerator;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;

import org.json.JSONArray;
import org.json.JSONObject;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import me.jasonhorkles.stormalerts.utils.LogUtils;

public class Alerts {
    public static final String historyDir = "StormAlerts/Alert History";

    private static final List<Long> dontDeleteMe = new ArrayList<>();
    private final String fa = Secrets.Area.FA.area();
    private final String ce = Secrets.Area.CE.area();
    private final String ka = Secrets.Area.KA.area();
    private final String nwf = Secrets.Area.NWF.area();
    private final String da = Secrets.Area.DA.area();

    public void checkAlerts() throws IOException {
        LogUtils logUtils = new LogUtils();
        System.out.println(logUtils.getTime(LogUtils.LogColor.YELLOW) + "Checking alerts...");

        dontDeleteMe.clear();

        JSONObject input;
        if (StormAlerts.testing) input = new JSONObject(Files.readString(Path.of(
            "StormAlerts/Tests/alerts-empty.json")));
        else {
            InputStream url = new Secrets().alertUrl().openStream();
            input = new JSONObject(new String(url.readAllBytes(), StandardCharsets.UTF_8));
            url.close();
        }

        JSONArray alerts = new JSONArray();
        String type = input.getString("type");
        // Feature (1 alert)
        if (type.equals("Feature")) alerts.put(input.get("properties"));
            // FeatureCollection (2+ alerts)
        else for (Object feature : input.getJSONArray("features"))
            alerts.put(new JSONObject(feature.toString()).getJSONObject("properties"));

        if (alerts.isEmpty()) {
            alertChannel.purgeMessages(alertChannel.getIterableHistory().complete());

            // Delete the alert file history
            //noinspection DataFlowIssue - It should exist
            List<File> files = Arrays.stream(new File(historyDir).listFiles()).toList();
            for (File file : files) //noinspection ResultOfMethodCallIgnored
                file.delete();
            return;
        }

        boolean hasUpdated = false;
        boolean isDifferentDesc = false;
        // For each alert
        for (Object object : alerts) {
            JSONObject alert = new JSONObject(object.toString());

            String alertType = alert.getString("messageType");
            if (!alertType.equals("Alert") && !alertType.equals("Update")) continue;

            String description = alert.getString("description");

            // Replace extra spaces with a single space
            description = description.replaceAll(" {2,}", " ");

            // Format newlines
            // Step 1: Replace double newlines with a temporary placeholder (§)
            description = description.replace("\n\n", "§");
            // Step 2: Replace newlines with a space
            description = description.replace("\n", " ");
            // Step 3: Replace the temporary placeholder with a single newline
            description = description.replace("§", "\n");

            // Ignore alerts for (irrelevant) places outside of the region before we format everything else
            String area = alert.getString("areaDesc");
            String[] locations = {
                fa,
                ce,
                ka,
                nwf,
                da
            };

            String areaLower = area.toLowerCase();
            String descriptionLower = description.toLowerCase();

            boolean irrelevantLoc = true;
            for (String location : locations) {
                String locationLower = location.toLowerCase();
                if (areaLower.contains(locationLower) || descriptionLower.contains(locationLower)) {
                    irrelevantLoc = false;
                    break;
                }
            }
            if (irrelevantLoc) continue;

            // NWF-only
            boolean nwfInArea = areaLower.contains(nwf.toLowerCase());
            boolean nwfNotInDesc = !descriptionLower.contains(nwf.toLowerCase());

            String[] otherLocations = {
                fa,
                ce,
                ka,
                da
            };
            boolean otherLocsNotPresent = true;
            for (String other : otherLocations) {
                String otherLower = other.toLowerCase();
                if (areaLower.contains(otherLower) || descriptionLower.contains(otherLower)) {
                    otherLocsNotPresent = false;
                    break;
                }
            }

            boolean isNwfOnly = nwfInArea && nwfNotInDesc && otherLocsNotPresent;

            // Format small headers
            // Seen NWS formats for headers:
            // * HEADER A...
            // HEADER B...
            Pattern pattern = Pattern.compile("(^|\\n)\\*? ?([A-Z ]+\\.\\.\\.)");
            Matcher matcher = pattern.matcher(description);

            // Replace all occurrences of the above pattern
            StringBuilder result = new StringBuilder();
            // Append the matched group with the new format, removing the '* ' if it exists
            while (matcher.find()) matcher.appendReplacement(
                result,
                matcher.group(1) + "## " + matcher.group(2));
            matcher.appendTail(result);
            description = result.toString();

            // Format "* Locations impacted include"
            description = description.replaceAll(
                "(\\* )?Locations impacted include",
                "### Locations impacted include");

            // Format "This includes the following highways"
            description = description.replace(
                "This includes the following highways",
                "### This includes the following highways");

            // Replace ... with a newline
            description = description.replace("...", "\n");

            // Format bullet points
            // ' - ' -> '\n- '
            description = description.replace(" - ", "\n- ");

            // Format indentations
            description = description.replace("\n ", "\n- ");

            // Finally, bold the relevant areas
            description = boldAreas(description);

            String id = alert.getString("id").replaceFirst("urn:oid:", "");
            // For each message in the channel
            List<Message> messages = alertChannel.getIterableHistory().complete();
            boolean sameAlert = false;
            for (Message message : messages) {
                // If the message has no embeds, delete it and continue
                if (message.getEmbeds().isEmpty()) {
                    message.delete().queue();
                    continue;
                }

                // If the ID is the same, don't send an update
                //noinspection DataFlowIssue - Every embed will have fields
                if (message.getEmbeds().getFirst().getFields().get(3).getValue().equals(id)) {
                    sameAlert = true;
                    dontDeleteMe.add(message.getIdLong());
                    break;
                }
            }
            if (sameAlert) continue;

            // If the alert is an update
            Message alertMessage = null;
            if (alertType.equals("Update")) {
                boolean idFound = false;
                // Scan messages for the old ID(s)
                for (Message message : messages) {
                    if (idFound) break;
                    // Get the old ID(s)
                    for (Object references : alert.getJSONArray("references")) {
                        String identifier = new JSONObject(references.toString()).getString("identifier")
                            .replaceFirst("urn:oid:", "");

                        // Compare if the footer has that ID
                        //noinspection DataFlowIssue - Every embed will have fields
                        if (message.getEmbeds().getFirst().getFields().get(3).getValue().equals(identifier)) {
                            alertMessage = message;
                            idFound = true;
                            break;
                        }
                    }
                }

                if (!idFound) alertType = "Alert";
            }

            long sent = Instant.from(DateTimeFormatter.ISO_INSTANT.parse(alert.getString("sent")))
                .toEpochMilli() / 1000;

            long effective = Instant.from(DateTimeFormatter.ISO_INSTANT.parse(alert.getString("onset")))
                .toEpochMilli() / 1000;

            // "ends" is optional; fall back to the always-present "expires" if missing
            long ends = Instant
                .from(DateTimeFormatter.ISO_INSTANT.parse(alert.getString(alert.isNull("ends") ? "expires" : "ends")))
                .toEpochMilli() / 1000;

            String boldArea = boldAreas(area);
            String certainty = alert.getString("certainty");
            String event = alert.getString("event");
            String instruction;
            if (alert.isNull("instruction")) instruction = "None";
            else instruction = "- " + alert.getString("instruction").replace("\n", " ").replace("  ", "\n- ");
            String sender = alert.getString("senderName");
            String severity = alert.getString("severity");
            String urgency = alert.getString("urgency");

            if (alertMessage == null)
                System.out.println(logUtils.getTime(LogUtils.LogColor.GREEN) + "Got an alert! " + event);
            else
                System.out.println(logUtils.getTime(LogUtils.LogColor.GREEN) + "Got an update for the \"" + event + "\" alert!");

            EmbedBuilder embed = new EmbedBuilder();
            embed.setAuthor(
                sender,
                null,
                "https://pbs.twimg.com/profile_images/1076936762377814016/AOf7ktiH.jpg");
            embed.setTitle("Issued <t:" + sent + ":F>\nStarts <t:" + effective + ":F>\nEnds <t:" + ends + ":F>");
            embed.setThumbnail(getThumbnailImage(event));

            List<MessageEmbed.Field> fields = new ArrayList<>();
            fields.add(new MessageEmbed.Field("Instruction", instruction, false));
            fields.add(new MessageEmbed.Field("Certainty", certainty, true));
            fields.add(new MessageEmbed.Field("Urgency", urgency, true));
            fields.add(new MessageEmbed.Field("UID", id, false));

            switch (severity) {
                case "Extreme" -> embed.setColor(new Color(212, 43, 65));
                case "Severe" -> embed.setColor(new Color(236, 143, 0));
                case "Moderate" -> embed.setColor(new Color(248, 202, 77));
                case "Minor" -> embed.setColor(new Color(126, 177, 84));
                default -> embed.setColor(new Color(50, 55, 61));
            }

            embed.setDescription(description);
            for (MessageEmbed.Field field : fields) embed.addField(field);

            switch (alertType) {
                case "Alert" -> {
                    String ping = isNwfOnly ? "" : "<@&850471646191812700>\n";
                    String message = ping + "**[" + severity.toUpperCase() + "] " + event + "** for " + boldArea;
                    if (severity.equalsIgnoreCase("Extreme")) message = message.replaceFirst(
                        ping,
                        "<@&850471646191812700>\n<a:weewoo:1083615022455992382> ");

                    dontDeleteMe.add(alertChannel.sendMessage(message).setEmbeds(embed.build()).complete()
                        .getIdLong());
                }

                case "Update" -> {
                    // Check if the description has actually changed
                    String oldDescription = alertMessage.getEmbeds().getFirst().getDescription();
                    //noinspection DataFlowIssue - Every embed will have a description
                    if (!oldDescription.equalsIgnoreCase(description)) isDifferentDesc = true;

                    if (isDifferentDesc) {
                        // Create a diff checker
                        DiffRowGenerator generator = DiffRowGenerator.create().showInlineDiffs(true)
                            .mergeOriginalRevised(true).inlineDiffByWord(true)
                            .replaceOriginalLinefeedInChangesWithSpaces(false).oldTag(_ -> "~~")
                            .newTag(_ -> "__").build();

                        // Generate diffs
                        List<DiffRow> diff = generator.generateDiffRows(
                            List.of(oldDescription),
                            List.of(description));

                        // Get the updated text with the diff formatting applied
                        Stream<DiffRow> diffStream = diff.stream();
                        // Add a space after strikethrough for better readability
                        String diffText = diffStream.map(DiffRow::getOldLine)
                            .collect(Collectors.joining("\n")).replace("~~__", "~~ __");
                        diffStream.close();

                        // Save diffs in a file
                        String fileName = alertMessage.getId() + ".txt";
                        Path path = Path.of(historyDir, fileName);
                        Files.writeString(path, diffText);
                    }

                    String message = "<@&850471690093854810>\n**[" + severity.toUpperCase() + "] " + event + "** for " + boldArea;
                    if (severity.equalsIgnoreCase("Extreme")) message = message.replaceFirst(
                        "<@&850471690093854810>\n",
                        "<@&850471690093854810>\n<a:weewoo:1083615022455992382> ");
                    embed.setFooter("Updated");
                    embed.setTimestamp(Instant.now());

                    dontDeleteMe.add(alertMessage.editMessage(message).setEmbeds(embed.build()).setComponents(
                            ActionRow.of(Button.secondary("viewchanges", "View changes"))).complete()
                        .getIdLong());
                    hasUpdated = true;
                }
            }
        }

        // Delete inactive alerts
        Stream<Message> history = alertChannel.getIterableHistory().complete().stream();
        List<Long> deleteTheseMessages = history.map(Message::getIdLong).collect(Collectors.toCollection(
            ArrayList::new));
        history.close();
        // Remove all the saved messages from the to-delete list
        deleteTheseMessages.removeAll(dontDeleteMe);

        // Delete the remaining to-delete messages
        for (Long id : deleteTheseMessages)
            alertChannel.retrieveMessageById(id).queue(msg -> {
                System.out.println(logUtils.getTime(LogUtils.LogColor.GREEN) + "Deleted \"" + msg
                    .getContentStripped().replaceFirst(".*\n.*] ", "") + "\" alert as it no longer exists.");
                msg.delete().queue();

                // Delete the alert file
                File file = new File(historyDir + "/" + id + ".txt");
                if (file.exists()) //noinspection ResultOfMethodCallIgnored
                    file.delete();
            });

        // Alert if any alert has been updated and the description actually changed
        if (hasUpdated && isDifferentDesc) alertChannel.sendMessage("<@&850471690093854810>").queue(del -> del
            .delete().queueAfter(250, TimeUnit.MILLISECONDS));
    }

    private String boldAreas(String input) {
        List<String> areas = List.of(fa, ce, ka, nwf, da);
        // Replace all areas with bolded areas, including the uppercase version
        return areas.stream().flatMap(area -> Stream.of(area, area.toUpperCase())).reduce(
            input,
            (result, area) -> result.replace(area, "**" + area + "**"));
    }

    private String getThumbnailImage(String event) {
        if (event.contains("911")) return "https://i.imgur.com/2mgDk4o.png";

        else if (event.contains("Administrative")) return "https://i.imgur.com/vin99pg.png";

        else if (event.contains("Air")) return "https://i.imgur.com/x1tuier.png";

        else if (event.contains("Avalanche") || event.contains("Blizzard"))
            return "https://i.imgur.com/hHaZu7V.png";

        else if (event.contains("Child Abduction")) return "https://i.imgur.com/iKfjHvJ.png";

        else if (event.contains("Cold")) return "https://i.imgur.com/8Nl95yj.png";

        else if (event.contains("Dense") || event.contains("Dust")) return "https://i.imgur.com/5mr5tdE.png";

        else if (event.contains("Earthquake")) return "https://i.imgur.com/EzkHaS9.png";

        else if (event.contains("Fire") || event.contains("Red Flag"))
            return "https://i.imgur.com/l32qJEQ.png";

        else if (event.contains("Flood")) return "https://i.imgur.com/FDMPofR.png";

        else if (event.contains("Freez") || event.contains("Frost")) return "https://i.imgur.com/EbyDtkB.png";

        else if (event.startsWith("Gale") || event.contains("Hurricane") || event.contains("Wind"))
            return "https://i.imgur.com/1enWCAZ.png";

        else if (event.contains("Heat")) return "https://i.imgur.com/cbXxlFp.png";

        else if (event.contains("Snow") || event.contains("Winter")) return "https://i.imgur.com/WIuOQ7q.png";

        else if (event.toLowerCase().contains("storm") || event.contains("Weather Statement"))
            return "https://i.imgur.com/ZetclP9.png";

        else if (event.contains("Tornado")) return "https://i.imgur.com/n1FnZAb.gif";

        else return "https://i.imgur.com/IknTfHZ.png";
    }
}
