package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.model.entity.FPlayer;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;

import java.util.List;
import java.util.Map;

/**
 * Shared paginated list renderer for {@code /friend list}, {@code /friend requests},
 * {@code /party list}, and {@code /channel list}.
 */
final class PaginatedListRenderer {

    record RenderedLine(String text, TagResolver resolver) {
        static RenderedLine plain(String text) {
            return new RenderedLine(text, null);
        }
    }

    @FunctionalInterface
    interface LineFormatter<T> {
        RenderedLine format(int index, T item);
    }

    private PaginatedListRenderer() {}

    static <T> void send(SocialCommandSupport support,
                         FPlayer actor,
                         List<T> items,
                         int page,
                         int perPage,
                         String header,
                         String footerTemplate,
                         String footerCommand,
                         LineFormatter<T> lineFormatter) {
        int safePerPage = Math.max(1, perPage);
        int countPage = Math.max(1, (int) Math.ceil((double) items.size() / safePerPage));
        if (page < 1 || page > countPage) {
            support.sender.sendSystem(actor, SocialLocalization::nullPage, Map.of());
            return;
        }

        List<T> slice = items.subList((page - 1) * safePerPage, Math.min(items.size(), page * safePerPage));
        StringBuilder sb = new StringBuilder();
        sb.append(header).append("<br>");

        TagResolver resolvers = TagResolver.empty();
        for (int i = 0; i < slice.size(); i++) {
            RenderedLine line = lineFormatter.format(i, slice.get(i));
            sb.append(line.text()).append("<br>");
            if (line.resolver() != null) {
                resolvers = TagResolver.resolver(resolvers, line.resolver());
            }
        }

        sb.append(SocialCommandSupport.formatFooter(footerTemplate, footerCommand, page, countPage));
        support.sender.sendFormatted(actor, sb.toString(), resolvers);
    }
}
