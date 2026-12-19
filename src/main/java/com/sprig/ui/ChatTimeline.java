package com.sprig.ui;

import com.sprig.application.SourceReferenceService;
import com.sprig.domain.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 每个事件使用所属助手消息的原文偏移，跨正文或提议时结束当前工具组。 */
final class ChatTimeline {
    private final Function<String, String> markdown;
    private final Map<String, String> completed = new HashMap<>();

    ChatTimeline(Function<String, String> markdown) { this.markdown = markdown; }

    String html(List<ChatMessage> messages, List<ChatEvent> events, String live, boolean archived) {
        return html(messages, events, live, archived, List.of());
    }

    String html(List<ChatMessage> messages, List<ChatEvent> events, String live, boolean archived,
                List<SourceReferenceService.SourceView> sources) {
        var byMessage = events.stream().collect(Collectors.groupingBy(ChatEvent::messageId));
        Map<String, List<SourceReferenceService.SourceView>> bySource = sources == null ? Map.of()
                : sources.stream().filter(source -> source.messageId() != null && !source.messageId().isBlank())
                        .collect(Collectors.groupingBy(SourceReferenceService.SourceView::messageId,
                                LinkedHashMap::new, Collectors.toList()));
        StringBuilder out = new StringBuilder();
        ChatMessage previous = null;
        for (ChatMessage m : messages) {
            boolean user = m.role() == MessageRole.USER;
            boolean pending = m.status().isInFlight();
            String text = pending ? live : m.content();
            List<ChatEvent> parts = byMessage.getOrDefault(m.id(), List.of());
            out.append("<article class='message ").append(user ? "user" : "assistant")
                    .append(pending ? " streaming" : "").append("' id='").append(escape(m.id())).append("'>");
            if (m.status() == RequestStatus.COMPLETED && parts.isEmpty() && !text.isEmpty()) {
                // 已完成的消息不可改写，增量刷新时无需重新解析全部历史。
                out.append("<section class='body'>").append(completed.computeIfAbsent(m.id(),
                        ignored -> markdown.apply(text))).append("</section>");
            } else appendBody(out, text, parts, archived);
            if (m.status() != RequestStatus.COMPLETED) {
                out.append("<div class='").append(pending ? "running" : "error").append("'>")
                        .append(status(m)).append("</div>");
            }
            if (user) appendSources(out, bySource.get(m.id()));
            if (!pending) actions(out, m, previous, archived);
            out.append("</article>");
            previous = m;
        }
        return out.toString();
    }

    /** 来源条只挂在对应的用户消息下，位于正文与操作之间，不进入助手文本或模型上下文。 */
    private void appendSources(StringBuilder out, List<SourceReferenceService.SourceView> sources) {
        if (sources == null || sources.isEmpty()) return;
        out.append("<section class='sources' aria-label='消息来源'><span class='sources-label'>来源</span>");
        for (var source : sources) sourceChip(out, source);
        out.append("</section>");
    }

    private void sourceChip(StringBuilder out, SourceReferenceService.SourceView source) {
        String id = escape(source.path() + "\n" + source.formattedLabel());
        String tip = escape(FilePresentation.sourceTooltip(source));
        String state = source.stale() ? " stale" : source.missing() ? " missing" : "";
        boolean blocked = source.missing() || !source.openable();
        out.append("<span class='source-item").append(state).append("'>");
        if (blocked) {
            out.append("<span class='source-chip").append(state).append("' title='").append(tip)
                    .append("' aria-disabled='true'><span class='source-label'>")
                    .append(escape(source.formattedLabel())).append("</span>");
        } else {
            out.append("<button class='source-chip").append(state).append("' data-action='open-source' data-id='")
                    .append(id).append("' title='").append(tip).append("'><span class='source-label'>")
                    .append(escape(source.formattedLabel())).append("</span>");
        }
        String badge = FilePresentation.statusBadge(source.status());
        if (!badge.isEmpty()) out.append("<span class='source-badge'>").append(escape(badge)).append("</span>");
        out.append(blocked ? "</span>" : "</button>");
        out.append("<button class='source-copy' data-action='copy-location' data-id='").append(id)
                .append("' title='复制位置' aria-label='复制位置'>").append(ReadingView.icon("copy")).append("</button>");
        out.append("</span>");
    }

    private void appendBody(StringBuilder out, String text, List<ChatEvent> parts, boolean archived) {
        int from = 0;
        long proposals = parts.stream().filter(e -> "PENDING".equals(e.decision()) && e.suggestion() != null).count();
        for (int i = 0; i < parts.size();) {
            ChatEvent event = parts.get(i);
            int stop = Math.clamp(event.textOffset(), from, text.length());
            body(out, text.substring(from, stop));
            from = stop;
            if (event.suggestion() != null) {
                suggestion(out, event, archived, proposals > 1);
                if ("PENDING".equals(event.decision())) proposals = 0;
                i++;
            } else {
                int end = i + 1;
                while (end < parts.size() && parts.get(end).textOffset() == event.textOffset()
                        && parts.get(end).suggestion() == null) end++;
                tools(out, parts.subList(i, end));
                i = end;
            }
        }
        body(out, text.substring(from));
    }

    private void body(StringBuilder out, String text) {
        if (!text.isEmpty()) out.append("<section class='body'>").append(markdown.apply(text)).append("</section>");
    }

    private void tools(StringBuilder out, List<ChatEvent> calls) {
        ChatEvent last = calls.getLast();
        boolean active = last.summary() == null && last.decision() == null;
        boolean failed = calls.stream().anyMatch(e -> e.summary() == null || !e.summary().success());
        out.append("<details class='tools'").append(failed ? " open" : "").append("><summary>")
                .append(active ? "正在调用 " + escape(last.toolName()) : "已执行 " + calls.size() + " 次工具调用")
                .append(failed && !active ? " · 有失败或中断" : "").append("</summary>");
        for (var call : calls) {
            var result = call.summary();
            String status = result != null ? (result.success() ? "成功" : "失败")
                    : call.decision() == null ? "执行中" : "中断，结果未知";
            out.append("<details><summary class='").append(result != null && result.success() ? "status"
                    : status.equals("执行中") ? "running" : "error").append("'>")
                    .append(escape(call.toolName())).append(" · ").append(status).append("</summary>");
            if (result != null) out.append("<pre>参数：").append(escape(result.argumentsPreview()))
                    .append("\n结果：").append(escape(result.resultPreview())).append("</pre>");
            out.append("</details>");
        }
        out.append("</details>");
    }

    private void suggestion(StringBuilder out, ChatEvent event, boolean archived, boolean batch) {
        var s = event.suggestion();
        out.append("<section class='proposal'><strong>").append(escape(s.title())).append("</strong><p>")
                .append(escape(s.intent())).append("</p><p>").append(escape(s.reason())).append("</p>");
        if ("PENDING".equals(event.decision()) && !archived) {
            out.append(button("accept", s.id(), "check", "接受", true))
                    .append(button("accept-side", s.id(), "columns-2", "在右侧接受", false))
                    .append(button("reject", s.id(), "x", "拒绝", true));
            if (batch) out.append(button("batch", s.id(), "list-checks", "接受本轮全部提议", true));
        } else out.append(switch (event.decision()) {
            case "ACCEPTED" -> "已接受";
            case "REJECTED" -> "已拒绝";
            default -> "待处理";
        });
        out.append("</section>");
    }

    private void actions(StringBuilder out, ChatMessage m, ChatMessage previous, boolean archived) {
        String id = m.id();
        out.append("<footer class='actions'>").append(button("copy", id, "copy", "复制原文", false));
        if (!archived && m.status() == RequestStatus.COMPLETED && !m.content().isBlank()) {
            if (m.role() == MessageRole.USER) out.append(button("edit", id, "pencil", "编辑并建枝", false));
            else if (previous != null && previous.role() == MessageRole.USER
                    && Objects.equals(previous.requestId(), m.requestId())) {
                out.append(button("regenerate", id, "refresh-cw", "在新分支重新生成", false));
            }
            out.append(button("branch", id, "git-branch", "从此处创建分支", false))
                    .append(button("quote", id, "quote", "引用消息", false));
        }
        if (!archived && m.status().isRetryable() && m.requestId() != null) {
            out.append(button("retry", id, "rotate-ccw", "重试", true));
        }
        out.append("</footer>");
    }

    private String button(String action, String id, String icon, String label, boolean text) {
        return "<button data-action='" + action + "' data-id='" + escape(id) + "' title='" + label
                + "' aria-label='" + label + "'>" + ReadingView.icon(icon) + (text ? label : "") + "</button>";
    }

    private String status(ChatMessage m) {
        return switch (m.status()) {
            case PENDING, STREAMING -> "生成中…";
            case CANCELLED -> "已取消";
            case TRUNCATED -> statusWithReason("回复已截断", m);
            case INTERRUPTED -> statusWithReason("上次请求已中断", m);
            case FAILED -> "请求失败 " + escape(m.errorMessage());
            default -> "";
        };
    }

    private static String statusWithReason(String label, ChatMessage message) {
        String reason = message.errorMessage();
        return reason == null || reason.isBlank() ? label : label + " · " + escape(reason);
    }

    private static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("'", "&#39;").replace("\"", "&quot;");
    }
}
