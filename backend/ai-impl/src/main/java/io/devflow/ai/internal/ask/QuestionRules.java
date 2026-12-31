package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.board.api.ProjectFacts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a Vietnamese or English question into a filter, without a model. Every word must be used by a rule or be a
 * known filler. Anything else is {@link Interpretation.Unknown}, because a word that is skipped may be the one that
 * changes the meaning ("không", "not").
 */
final class QuestionRules {
    private static final int MAX_NAME_WORDS = 4;
    private static final int MAX_TEXT = 100;

    private static final String I = "(?:@me|toi|minh|em)";
    private static final String TASK = "(?:viec|task|tasks|cards|tickets|issues)";
    /** "tới" stays apart from "tôi". */
    private static final String AHEAD = "(?:toi|tới|sap toi|sap tới|nua)";
    private static final String WAIT = "(?:cho|chờ)";
    private static final String DONE = "(?:xong|hoan thanh|hoan tat)";
    private static final String DO = "(?:lam|phu trach|nhan|giu|xu ly|dam nhan|thuc hien)";
    private static final String DUE = "(?:(?:co |den |toi |tới |dang )*(?:han chot|han|deadline)(?: la| vao| trong| ngay)*"
            + "|(?:due|due in|due by|due within|due during))";

    private static final String NAME_WORD = "(?!(?:dang|de|da|can|nao|duoc) )[^ |_]+";
    private static final Pattern REVIEWERS = words("(?<=[^ ] )(?:" + WAIT + "|đợi|doi|moi|mời|nho|nhờ|can)(?: "
            + NAME_WORD + "){1,3} (?:review|duyet|approve)"
            + "|(?<!cua )" + I + "(?: dang)?(?: can| phai)+ (?:review|duyet|approve)"
            + "|(?:nguoi|ai|who)(?: dang| is| s| se| should| can)* (?:review|reviewing|reviews|duyet|approve)"
            + "|(?:waiting|pending|need|needs|awaiting)(?: for| on)? (?:my|me|[^ |_]+ s)(?: to)? "
            + "(?:review|approval|approve)"
            + "|waiting (?:for|on)(?: [^ |_]+){1,3} to (?:review|approve)"
            + "|(?:i|me) (?:need|needs|have|should)(?: to)? (?:review|approve)|should i (?:review|approve)"
            + "|review requests?|requested reviews?|reviewers?");

    private static final Pattern CHANGES = words("(?:co )?(?:nhung |cai )?gi (?:la )?(?:dang |vua |da )*"
            + "(?:moi|thay doi|xay ra)(?: nhat)?|(?:co )?(?:nhung |cac )?(?:thay doi|cap nhat|tin)(?: nao| gi)?(?: moi)?"
            + "(?: nhat)?|(?:what|whats|what s|what is|anything|what are the)(?: has| have| is)? "
            + "(?:new|changed|happened|changes)|(?:show |list )?(?:the )?(?:recent |latest )?(?:changes|updates)");
    private static final Pattern CHANGES_REST = words("(?:trong |tu |in |during |over |since )?(?:the )?(?:tuan nay|"
            + "tuan qua|7 ngay (?:qua|gan day|vua qua)|may ngay (?:qua|nay)|gan day|hom nay|hom qua|vua qua|this week|"
            + "last 7 days|past week|last few days|recently|lately|today|yesterday)|da|vua|moi|latest|recent|thay doi|"
            + "sprint(?: nay| hien tai)?|(?:this|current) sprint");

    private static final Pattern JUDGEMENT = words("(?:xong |hoan thanh |ve dich )?kip(?: tien do| han| deadline| xong"
            + "| hoan thanh| ve dich)*|dung (?:han|tien do|deadline)(?= (?:khong|hay khong|chu|chua) )"
            + "|(?:bi )?tre tien do(?= khong )|on track|on schedule"
            + "|make it(?: in time| on time)?|(?:finish|done|complete|finished|completed)(?: it| the sprint| this sprint"
            + "| everything| all)?(?: on| in) time|(?:meet|make|hit) the deadline"
            + "|will (?:we|it|this|the sprint|this sprint|the project|the team) (?:be )?(?:finish|done|finished)");
    private static final Pattern SPRINT_DONE = words("(?:da |sap )?" + DONE + " chua");
    private static final Pattern JUDGEMENT_REST = words("(?:cac |moi )?sprint(?: nay| hien tai)?|(?:the )?(?:this |current )"
            + "sprint|(?:chung |nhom |doi )(?:ta|toi|minh|@me)?|nhom|doi|team|" + I + "|we|us|our|it|lieu|se|lam|xong|het|"
            + DONE + "|khong|chua|chu|hay khong|on|in|finish|going to|gonna|able to|will|be|by the end|"
            + "(?:the )?(?:whole )?project|everything|to");

    private static final Pattern FOLLOW_UP = Pattern.compile("(?<=^ )(?:(?:the|vay)(?: the)?(?: thi)? con(?! bao nhieu| may)"
            + "|con(?! bao nhieu| may| viec| gi| lai| nhung| cac| ai| nao| task| cong viec)|(?:and )?(?:what|how) about"
            + "|and|va|the)(?= )|(?<=^ )con(?= .{1,200} thi sao $)");

    private static final Pattern START = Pattern.compile("(?<=^ )(?:(?:hay |vui long |lam on |giup |please |can you "
            + "|could you )*(?:(?:cho|giup) " + I + "(?: xem| biet| hoi)*|(?:show|give|tell|list|find|get)(?: me| us)?"
            + "|liet ke|tim|xem)|" + I + " (?:muon|can) (?:xem|biet|tim|hoi)"
            + "|i (?:want|need|would like|d like) to (?:see|know)|let me (?:see|know))(?= )");
    private static final Pattern END = Pattern.compile("(?<= )(?:(?:hay )?khong|khong (?:a|nhi|vay)|or not)(?= $)");
    private static final Pattern EVERYTHING = words("(?:tat ca|toan bo|moi|all|every|bao nhieu|how many|danh sach)"
            + "(?: (?:cac|nhung|the|of|my|cong))* " + TASK);

    private static final Pattern NEXT_SPRINT = words("sprint (?:sau|toi|tới|ke tiep|tiep theo|tiep|ke)"
            + "|(?:the )?(?:next|upcoming) sprint");
    private static final Pattern THIS_SPRINT = words("sprint(?: nay| hien tai| hien nay| dang chay)"
            + "|(?:the )?(?:this|current|active) sprint|sprint");

    private static final Pattern LABEL = Pattern.compile("nhan|label|labels|labelled|labeled|tag|tags|tagged");
    private static final Pattern KEY = Pattern.compile("t(?:-0*(\\d{1,9})|0*(\\d{2,9}))");
    private static final Pattern QUOTED = Pattern.compile("[\"“”„«»]([^\"“”„«»]{1,100})[\"“”„«»]");
    private static final Pattern QUOTED_NAME = Pattern.compile(".*(?:^| )(?:nhan|labels?|tags?|labelled|labeled|tagged"
            + "|sprint|cua|cho|of|to|for)", Pattern.DOTALL);
    private static final Pattern ABOUT = words("ve|lien quan (?:den|toi|tới)|co (?:chu|tu|tu khoa)|(?:co )?tieu de"
            + "(?: co| la)*|about|related to|regarding|concerning|mentioning|containing|titled");
    private static final Pattern ABOUT_QUOTED = words("(?:ve|lien quan (?:den|toi|tới)|co (?:chu|tu|tu khoa)|(?:co )?"
            + "tieu de(?: co| la)*|about|related to|regarding|concerning|mentioning|containing|titled)(?= \\|)");
    private static final Set<String> TEXT_EDGE = Set.of("nao", "gi", "vay", "a", "nhe", "thi", "sao", "va", "and", "cua",
            "that", "are", "is", "which", "dang", "nhung", "cac", "please", "viec", "the", "tasks", "task", "ma", "con",
            "co", "la", "trong", "in");
    private static final Set<String> NEGATIONS = Set.of("khong", "chua", "hoac", "hay", "tru", "ngoai", "not", "or",
            "except", "but", "without", "no");

    /** What stands around a person: "của Bảo", "giao cho bạn Bảo", "Bảo's", "Bảo phụ trách". */
    private static final Pattern AROUND_PERSON = words("(?:(?:duoc |dang |da )*giao cho |(?<!dang )cho |cua |do "
            + "|assigned to |owned by |of |for |(?<=(?:done|completed|finished|handled) )by )?(?:anh |chi |ban )?@p(?: s)?"
            + "(?: " + DO + ")?");
    private static final Pattern THE_CALLER = words("(?:(?:duoc |dang |da )*giao cho |cua |do |assigned to |of |for )?"
            + "(?:@me|toi|em)(?: " + DO + ")?|(?<!cua )(?:(?:assigned to |of |for )?(?:my|me|mine|i m|i am|i))");
    private static final Pattern ENGLISH = words("of|the|is|are|what|which|show|to|for|by|does|has");

    /** Words that are no name even when nothing else explains them. */
    private static final Set<String> NO_NAME = Set.of("yesterday", "today", "tomorrow", "last", "next", "this", "week",
            "month", "year", "day", "days", "team", "project", "sprint", "board", "backlog", "everyone", "anyone",
            "someone", "us", "our", "your", "their", "his", "her", "them", "all", "not", "or", "and", "but", "the",
            "release", "hom", "mai", "thang", "nam", "khach", "hang", "sep");

    private record Rule(Pattern words, String field, String value) {
    }

    private static Rule rule(String field, String value, String words) {
        return new Rule(words(words), field, value);
    }

    /** Values that need the rest of the question before they mean something. */
    private static final String WEEK = "@week";
    private static final String TODAY = "@today";
    private static final String PAST = "@past";

    /** Order matters: a longer phrase stands before the phrase it contains. */
    private static final List<Rule> BEFORE_SPRINTS = List.of(
            rule(null, null, "the con|con (?=.{1,200} thi sao )|(?:what|how) about|bao nhieu|how many|cong viec"
                    + "|giao cho ai|viec gi"),
            rule("assignee", FilterEngine.NOBODY, "(?:van )?chua(?: duoc| ai)?(?: giao| phan cong| gan)"
                    + "(?: cho)?(?: ai| nguoi nao| nguoi lam)?"
                    + "|(?:van )?(?:chua|khong)(?: co)? (?:ai|nguoi)(?: nao)?(?: " + DO + ")?"
                    + "|unassigned|not (?:yet )?assigned(?: to (?:anyone|anybody|someone))?"
                    + "|(?:with no|without an|without|no) (?:assignees?|owners?)"
                    + "|(?:nobody|no one)(?: is| has)?(?: working on| assigned| taken| picked up| owns)?"),
            rule(null, null, "ai (?:dang |duoc |se |da )*(?:" + DO + "|giao)"
                    + "|who (?:is |s |are )?(?:working on|doing|handling|has|owns|responsible for)"),
            rule("sprint", FilterEngine.NOBODY, "(?:dang |nam |o )*ngoai (?:cac |moi )?sprint"
                    + "|(?:chua|khong)(?: co| vao| thuoc| nam| xep| duoc xep| trong| o)* sprint(?: nao)?"
                    + "|(?:trong |o |in )?(?:the )?backlog"
                    + "|(?:not in|outside of|outside|without|no|out of)(?: a| any| the)? sprints?"));
    private static final List<Rule> RULES = List.of(
            rule("due", "NONE", "(?:khong|chua)(?: co| dat| duoc dat| gan)* (?:ngay )?(?:han chot|han|deadline)"
                    + "|(?:with no|without a|without any|without|no) (?:due dates?|deadlines?)"),
            rule("due", "SOON", "(?:dang )?sap (?:den han|toi han|tới han|het han|qua han|tre han|den deadline)"
                    + "|(?:" + DUE + " )?(?:trong )?(?:vong )?(?:3|ba) ngay " + AHEAD
                    + "|" + DUE + " (?:3|ba) ngay|due soon|upcoming(?: deadlines?)?"
                    + "|(?:due )?(?:in |within |for |over )?(?:the )?next (?:3|three) days"
                    + "|(?:due )?(?:in|within) (?:3|three) days"),
            rule("due", "OVERDUE", "(?:dang |da |bi )*(?:qua han|tre han|tre deadline|qua deadline|het han|tre)"
                    + "|overdue|over due|past due|late|past (?:the |their |its )?(?:due date|deadline)"),
            rule("due", "TODAY", DUE + " (?:hom nay|today)"),
            rule("due", "THIS_WEEK", DUE + " (?:tuan nay|this week)"),
            rule(TODAY, TODAY, "(?:trong |ngay |for )?(?:hom nay|today)"),
            rule(WEEK, WEEK, "(?:trong |in |during |for )?(?:tuan nay|this week)"),
            rule(PAST, PAST, "(?:trong |in |over |during )?(?:vong )?(?:the )?(?:tuan qua|7 ngay (?:qua|gan day|vua qua)"
                    + "|gan day|last (?:7|seven) days|past week|recently|lately)"),

            rule("code", "CI_FAILED", "(?:bi |dang |co )*(?:loi|hong|fail|failed|failing|broken|do) (?:o )?"
                    + "(?:ci|builds?|pipelines?)"
                    + "|(?:ci|builds?|pipelines?)(?: nao| dang| bi| co| is| are| has| have| that)* "
                    + "(?:loi|hong|fail|fails|failed|failing|failures?|errors?|do|broken|red|that bai)"),
            rule("code", "PR_OPEN", "prs?(?: nao| dang| con| van| are| is| that| currently| still)* "
                    + "(?:mo|open|chua merge|chua dong|chua duoc merge)|(?:open|unmerged) prs?"
                    // "PR của Bảo đang mở": the state is read as an unfinished task, which is what it means here.
                    + "|prs?(?= (?:[^ |_]+ |\\| ){1,5}(?:dang mo|mo|open) )"),
            rule("blocked", "YES", "(?:dang |van |con )*bi (?:" + TASK + " khac )?(?:chan|block|blocked)"
                    + "|(?:currently |still )*blocked"),

            rule("status", "DONE", "(?:trang thai|cot) " + DONE),
            rule("status", "TODO", "(?:o )?(?:trang thai|cot) can lam"),
            rule("status", "OPEN", "chua (?:duoc )?(?:lam )?" + DONE + "|(?:can|phai|can phai) (?:lam )?" + DONE
                    + "|(?:can phai|can|phai) lam|have to do|need to do|(?:van )?(?:dang do dang|do dang|dang mo|chua dong"
                    + "|con lai|con ton|ton dong)|con (?:nhung |lai )?gi|con (?=(?:bao nhieu |may |nhung |cac |cong |\\| )*"
                    + TASK + " )"
                    + "|(?:not|isn t|aren t|hasn t been|haven t been|not been)(?: yet)? (?:done|finished|completed|complete)"
                    + "(?: yet)?|unfinished|incomplete|uncompleted|outstanding|remaining|left"),
            rule("status", "TODO", "chua (?:duoc )?(?:bat dau|lam|dong den|dung den)|not (?:yet )?started|unstarted|to do|"
                    + "todo"),
            rule("status", "IN_REVIEW", "(?:dang |can |con )*" + WAIT + " (?:duoc )?(?:duyet|review|approve)"
                    + "|(?:dang |can )+(?:duoc )?(?:duyet|review)"
                    + "|(?:waiting for|pending|awaiting|ready for|in|under|needs?|being)(?: a)? (?:review|reviewed)"),
            rule(null, null, "(?:da |duoc |lam )*" + DONE + " chua"),
            rule("completed", "LAST_7_DAYS", "(?:vua|moi)(?: duoc| lam)* " + DONE + "|(?:just|newly) (?:done|finished"
                    + "|completed)"),
            rule("status", "DONE", "(?:da |duoc |lam )*" + DONE + "(?: roi| het)?|done|finished|completed|closed"),
            rule("status", "IN_PROGRESS", "dang (?:lam|thuc hien|tien hanh|xu ly|trien khai)(?: do)?|in progress"
                    + "|being worked on|working on|doing|ongoing|wip"),
            rule("status", "OPEN", "(?:still )?open"),

            rule("priority", "URGENT", "(?:khan cap|khan|gap|cap bach)|urgent|critical"),
            rule("priority", "HIGH_UP", "(?:muc |do )*uu tien (?:muc )?cao|quan trong|high priority|priority high|"
                    + "important"),
            rule("priority", "MEDIUM", "(?:muc |do )*uu tien (?:muc )?(?:vua|trung binh|binh thuong)|(?:medium|normal) "
                    + "priority"),
            rule("priority", "LOW", "(?:muc |do )*uu tien (?:muc )?thap|low priority"));

    private static final Pattern FILLERS = words("nhung|cac|viec|task|tasks|cards?|tickets?|items|ones?|nao|gi|cua|dang|co|la"
            + "|may|trong|o|thuoc|tren|liet ke|danh sach|tim|xem|con|thi sao|ra sao|thi|va|ai|duoc|vay|nhi|nhe|a|ạ|roi"
            + "|nguoi nao|tat ca|toan bo|moi|het|tong so|so luong|so|hien tai|hien nay|hien gio|bay gio|hien|giup|voi (?=$)"
            + "|(?:cho |cua |trong |toan |ca )?(?:du an|board|bang)(?: nay)?|(?:this |the |whole )*(?:board|project)|nhiem vu"
            + "|the(?! nao )|an|of|in|on|for|what|which|who|whose|is|are|there|any|all|every|that|have|has|do|does|show|list"
            + "|find|get|and|with|currently|now|still|please|s|re|assigned|number|count|total|been|was|were"
            + "|(?<=\\| )(?:prs?|tag|label)");

    private final Words words;
    private final AskFacts facts;
    private final PeopleNames names;
    private final Map<String, String> found = new LinkedHashMap<>();
    /** Words of a value that contradicts one already found. */
    private final List<String> conflicts = new ArrayList<>();
    private Set<UUID> people;
    private List<ProjectFacts.Sprint> sprints = List.of();
    private boolean noSprint;

    private QuestionRules(Words words, AskFacts facts) {
        this.words = words;
        this.facts = facts;
        this.names = new PeopleNames(facts.names());
    }

    private static Pattern words(String words) {
        return Words.pattern(words);
    }

    static Interpretation interpret(String question, ProjectFilter previous, AskFacts facts) {
        String text = question.replaceAll("(?i)\\bpull[ -]?requests?\\b", "PR");
        if (new Words(text).has(REVIEWERS)) {
            return new Interpretation.Missing(ProjectAnswer.Missing.REVIEWERS);
        }
        var changes = new QuestionRules(new Words(text), facts);
        if (changes.asks(CHANGES, CHANGES_REST)) {
            return new Interpretation.Changes();
        }
        for (Pattern judgement : List.of(JUDGEMENT, SPRINT_DONE)) {
            var rules = new QuestionRules(new Words(text), facts);
            rules.takeSprint();
            boolean other = rules.sprints.stream().anyMatch(sprint -> !"ACTIVE".equals(sprint.status()));
            boolean named = rules.noSprint || !rules.sprints.isEmpty() || rules.words.has(words("du an|project"));
            if (!other && (judgement == JUDGEMENT || named) && rules.asks(judgement, JUDGEMENT_REST)) {
                return new Interpretation.Judgement();
            }
        }
        return list(text, previous, facts);
    }

    /** Whether the question asks this and nothing else. */
    private boolean asks(Pattern what, Pattern rest) {
        words.take(FOLLOW_UP, Words.TAKEN);
        words.take(START, Words.TAKEN);
        if (words.take(what, Words.TAKEN) == null) {
            return false;
        }
        words.takeAll(rest, Words.TAKEN);
        words.takeAll(END, Words.TAKEN);
        words.takeAll(FILLERS, Words.FILLER);
        return words.rest().isEmpty();
    }

    private static Interpretation list(String question, ProjectFilter previous, AskFacts facts) {
        Matcher quoted = QUOTED.matcher(question);
        String text = null;
        var words = new Words(question);
        if (quoted.find() && !QUOTED_NAME.matcher(Folding.fold(question.substring(0, quoted.start()))).matches()
                && !Folding.fold(quoted.group(1)).isEmpty()) {
            text = quoted.group(1).strip();
            words = new Words(question.substring(0, quoted.start()), question.substring(quoted.end()));
        }
        return new QuestionRules(words, facts).list(text, previous);
    }

    private Interpretation list(String quoted, ProjectFilter previous) {
        boolean everything = words.has(EVERYTHING);
        boolean followUp = previous != null && words.take(FOLLOW_UP, Words.TAKEN) != null;
        words.take(START, Words.TAKEN);
        if (quoted != null) {
            found.put("text", quoted);
            words.take(ABOUT_QUOTED, Words.TAKEN);
        }
        takeLabel();
        takeKeys();
        takeNames(false);
        BEFORE_SPRINTS.forEach(this::apply);
        takeSprint();
        takeSlotNames();
        RULES.forEach(this::apply);
        if (words.has(THE_CALLER)) {
            words.takeAll(THE_CALLER, Words.TAKEN);
            mention(Set.of(facts.caller()), "");
        }
        takeAbout();
        words.takeAll(END, Words.TAKEN);
        words.takeAll(FILLERS, Words.FILLER);
        resolveTimes();
        boolean unknownPerson = takeRest();

        String rest = String.join(" ", conflicts.isEmpty() ? List.of(words.rest()) : conflicts);
        if (unknownPerson && conflicts.isEmpty()) {
            return new Interpretation.Missing(ProjectAnswer.Missing.PERSON);
        }
        boolean nothing = found.isEmpty() && people == null && sprints.isEmpty() && !noSprint;
        if (!rest.isEmpty() || nothing && (followUp || !everything)) {
            return new Interpretation.Unknown(rest);
        }
        if (noSprint) {
            return new Interpretation.Missing(ProjectAnswer.Missing.SPRINT);
        }
        return result(followUp ? previous : null);
    }

    private Interpretation result(ProjectFilter previous) {
        List<ProjectAnswer.Option> options = new ArrayList<>();
        for (ProjectAnswer.Named person : choices(people)) {
            for (ProjectAnswer.Named sprint : sprints.isEmpty() ? NO_CHOICE : sprintChoices()) {
                var fields = new LinkedHashMap<>(found);
                if (person.id() != null) {
                    fields.put("assignee", person.id().toString());
                }
                if (sprint.id() != null) {
                    fields.put("sprint", sprint.id().toString());
                }
                var label = new ArrayList<String>();
                if (people != null && people.size() > 1) {
                    label.add(person.name());
                }
                if (sprints.size() > 1) {
                    label.add(sprint.name());
                }
                options.add(new ProjectAnswer.Option(String.join(", ", label), complete(fields, previous)));
            }
        }
        if (options.size() > 1) {
            return new Interpretation.Choose(List.copyOf(options));
        }
        ProjectFilter filter = options.getFirst().filter();
        return new Interpretation.Filtered(filter, previous == null ? List.of() : changed(previous, filter));
    }

    private static final List<ProjectAnswer.Named> NO_CHOICE = List.of(new ProjectAnswer.Named(null, null, false));

    private List<ProjectAnswer.Named> choices(Set<UUID> ids) {
        return ids == null ? NO_CHOICE : ids.stream()
                .map(id -> new ProjectAnswer.Named(id, facts.names().getOrDefault(id, ""), false))
                .sorted(Comparator.comparing((ProjectAnswer.Named person) -> Folding.fold(person.name()))
                        .thenComparing(ProjectAnswer.Named::id))
                .toList();
    }

    private List<ProjectAnswer.Named> sprintChoices() {
        return sprints.stream().map(sprint -> new ProjectAnswer.Named(sprint.id(),
                FilterEngine.sprintName(sprint, facts), false)).toList();
    }

    private static ProjectFilter complete(Map<String, String> fields, ProjectFilter previous) {
        if (previous == null || FilterEngine.NOBODY.equals(fields.get("assignee"))) {
            if (fields.containsKey("assignee") && !fields.containsKey("completed")) {
                fields.putIfAbsent("status", "OPEN");
            }
        }
        if (previous == null) {
            return FilterFields.toFilter(fields);
        }
        Map<String, String> merged = FilterFields.of(previous);
        // Only finished tasks can be recently finished, so the newer of the two conditions replaces the other.
        if (fields.containsKey("completed")) {
            merged.remove("status");
        } else if (fields.containsKey("status") && !"DONE".equals(fields.get("status"))) {
            merged.remove("completed");
        }
        merged.putAll(fields);
        return FilterFields.toFilter(merged);
    }

    private static List<String> changed(ProjectFilter previous, ProjectFilter filter) {
        Map<String, String> before = FilterFields.of(previous);
        Map<String, String> after = FilterFields.of(filter);
        var fields = new TreeSet<>(before.keySet());
        fields.addAll(after.keySet());
        return fields.stream().filter(field -> !Objects.equals(before.get(field), after.get(field))).toList();
    }

    private void apply(Rule rule) {
        String text;
        while ((text = words.take(rule.words(), Words.TAKEN)) != null) {
            if (rule.field() != null) {
                put(rule.field(), rule.field().startsWith("@") ? text : rule.value(), text);
            }
        }
    }

    private void put(String field, String value, String text) {
        String old = found.putIfAbsent(field, value);
        if (old == null || old.equals(value) || field.startsWith("@")) {
            return;
        }
        // Of two conditions where one contains the other, the narrower one says both.
        if (field.equals("status") && value.equals("OPEN") && !old.equals("DONE")
                || field.equals("priority") && value.equals("HIGH_UP") && old.equals("URGENT")) {
            return;
        }
        if (field.equals("status") && old.equals("OPEN") && !value.equals("DONE")) {
            found.put(field, value);
            return;
        }
        conflicts.add(text);
    }

    /** "Tuần này" is when a task is due, but for a finished task it is when it was finished. */
    private void resolveTimes() {
        String week = found.remove(WEEK);
        String past = found.remove(PAST);
        String today = found.remove(TODAY);
        boolean done = "DONE".equals(found.get("status"));
        if (past != null || week != null && (done || found.containsKey("completed"))) {
            if (done) {
                found.remove("status");
                found.put("completed", "LAST_7_DAYS");
            } else if (!found.containsKey("completed")) {
                conflicts.add(past);
            }
        } else if (week != null) {
            put("due", "THIS_WEEK", week);
        }
        if (today != null && (done || found.containsKey("completed"))) {
            conflicts.add(today);
        } else if (today != null) {
            put("due", "TODAY", today);
        }
    }

    private void takeLabel() {
        List<String> labels = FilterEngine.labels(facts);
        for (int i = 0; i < words.size(); i++) {
            if (!words.free(i) || !LABEL.matcher(words.word(i)).matches()) {
                continue;
            }
            int start = i + 1;
            if (Set.of("la", "as", "with").contains(words.word(start))) {
                start++;
            }
            String best = null;
            int from = i;
            int to = i + 1;
            for (String label : labels) {
                int length = Words.split(label.replace('-', ' ')).size();
                if (length == 0 || best != null && length <= to - from - 1) {
                    continue;
                }
                if (matches(start, label, length)) {
                    best = label;
                    from = i;
                    to = start + length;
                } else if (best == null && matches(i - length, label, length)) {
                    best = label;
                    from = i - length;
                    to = i + 1;
                }
            }
            if (best != null) {
                String text = words.text(from, to);
                words.take(from, to, Words.TAKEN);
                words.takeAll(words("(?:duoc )?(?:gan|mang|co|with|have|the)(?= \\|)"), Words.TAKEN);
                put("label", best, text);
            }
        }
    }

    private boolean matches(int from, String name, int length) {
        return from >= 0 && from + length <= words.size() && free(from, from + length)
                && Folding.fold(words.text(from, from + length)).equals(Folding.fold(name.replace('-', ' ')));
    }

    private boolean free(int from, int to) {
        for (int i = from; i < to; i++) {
            if (!words.free(i)) {
                return false;
            }
        }
        return true;
    }

    private void takeKeys() {
        for (int i = 0; i < words.size(); i++) {
            Matcher key = KEY.matcher(words.word(i));
            if (words.free(i) && key.matches()) {
                String number = key.group(1) == null ? key.group(2) : key.group(1);
                String text = words.text(i, i + 1);
                words.take(i, i + 1, Words.TAKEN);
                put("text", "T-%03d".formatted(Long.parseLong(number)), text);
            }
        }
    }

    /** @param single whether one word is enough; otherwise at least two words of a name must stand together */
    private void takeNames(boolean single) {
        for (int length = names.longest(); length >= (single ? 1 : 2); length--) {
            for (int i = 0; i + length <= words.size(); i++) {
                if (free(i, i + length)) {
                    takeName(i, length);
                }
            }
        }
    }

    private boolean takeName(int from, int length) {
        var typed = new ArrayList<String>();
        for (int i = from; i < from + length; i++) {
            typed.add(words.lower(i));
        }
        Set<UUID> found = names.find(typed);
        // Without accents "minh" is also how "mình" is typed.
        if (length == 1 && words.word(from).equals("minh") && !words.accented() && !words.word(from + 1).equals("s")
                && !new Words(words.text(0, words.size())).has(ENGLISH)) {
            found = new TreeSet<>(found);
            found.add(facts.caller());
        }
        if (found.isEmpty()) {
            return false;
        }
        String text = words.text(from, from + length);
        words.take(from, from + length, Words.PERSON);
        words.take(Words.pattern("@p(?: @p)+"), Words.TAKEN);
        mention(found, text);
        return true;
    }

    /** One word is a name where a person must stand, even if it is also a common word such as "Lâm". */
    private void takeSlotNames() {
        for (int i = 0; i < words.size(); i++) {
            int name = Set.of("anh", "chi", "ban").contains(words.word(i)) && words.free(i + 1)
                    && isPersonSlot(i) && !names.find(List.of(words.lower(i + 1))).isEmpty() ? i + 1 : i;
            if (words.free(name) && (isPersonSlot(i) || words.word(i + 1).equals("s"))) {
                takeName(name, 1);
            }
        }
    }

    /** Whether the word at this place comes after "của", "giao cho", "of" or "assigned to". */
    private boolean isPersonSlot(int index) {
        String before = words.word(index - 1);
        return before.equals("cua") || before.equals("of")
                || before.equals("cho") && words.word(index - 2).equals("giao")
                || before.equals("to") && words.word(index - 2).equals("assigned");
    }

    private void mention(Set<UUID> who, String text) {
        if (FilterEngine.NOBODY.equals(found.get("assignee"))) {
            conflicts.add(text);
        }
        if (people == null) {
            people = who;
        } else {
            var both = new TreeSet<>(people);
            both.retainAll(who);
            if (both.isEmpty()) {
                conflicts.add(text);
            } else {
                people = both;
            }
        }
        words.takeAll(AROUND_PERSON, Words.TAKEN);
    }

    private void takeSprint() {
        List<ProjectFacts.Sprint> scope = FilterEngine.sprints(facts);
        for (int length = 6; length > 0; length--) {
            for (int i = 0; i + length <= words.size(); i++) {
                // A name of one word needs the word "sprint" in front of it.
                int from = length == 1 && words.word(i - 1).equals("sprint") ? i - 1 : i;
                if (length == 1 && from == i || !free(from, i + length)) {
                    continue;
                }
                String typed = Folding.fold(words.text(i, i + length));
                List<ProjectFacts.Sprint> named = scope.stream()
                        .filter(sprint -> Folding.fold(sprint.name().replace('-', ' ')).equals(typed)).toList();
                if (named.isEmpty() && length == 1 && typed.matches("\\d{1,9}")) {
                    named = scope.stream().filter(sprint -> typed.equals(number(sprint.name()))).toList();
                }
                if (!named.isEmpty()) {
                    words.take(from, i + length, Words.TAKEN);
                    mentionSprints(named, typed);
                    return;
                }
            }
        }
        List<ProjectFacts.Sprint> next = next(scope);
        if (!next.isEmpty() && words.take(NEXT_SPRINT, Words.TAKEN) != null) {
            mentionSprints(next, "sprint");
        } else if (!words.has(NEXT_SPRINT) && words.take(THIS_SPRINT, Words.TAKEN) != null) {
            List<ProjectFacts.Sprint> active =
                    scope.stream().filter(sprint -> "ACTIVE".equals(sprint.status())).toList();
            noSprint = active.isEmpty();
            mentionSprints(active, "sprint");
        }
    }

    private void mentionSprints(List<ProjectFacts.Sprint> which, String text) {
        if (found.containsKey("sprint")) {
            conflicts.add(text);
        }
        sprints = which;
    }

    /** The first planned sprint of every board. */
    private static List<ProjectFacts.Sprint> next(List<ProjectFacts.Sprint> scope) {
        var next = new LinkedHashMap<UUID, ProjectFacts.Sprint>();
        scope.stream().filter(sprint -> "PLANNED".equals(sprint.status()))
                .sorted(Comparator.comparing(ProjectFacts.Sprint::startDate,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .forEach(sprint -> next.putIfAbsent(sprint.boardId(), sprint));
        return List.copyOf(next.values());
    }

    /** The only number in a sprint name, or {@code null}. */
    private static String number(String name) {
        List<String> numbers = Words.split(name).stream().filter(word -> word.matches("\\d+")).toList();
        return numbers.size() == 1 ? numbers.getFirst() : null;
    }

    /** "về X", "about X": what follows is part of a title, up to the next condition. */
    private void takeAbout() {
        int intro = -1;
        for (int i = 0; i < words.size() && intro < 0; i++) {
            if (words.free(i) && words.take(ABOUT, Words.FILLER) != null) {
                intro = i;
            }
        }
        if (intro < 0) {
            return;
        }
        while (words.free(intro)) {
            intro++;
        }
        while (intro < words.size() && !words.free(intro)) {
            intro++;
        }
        int to = intro;
        while (words.free(to)) {
            to++;
        }
        boolean end = to == words.size();
        if (end && to > intro && words.word(to - 1).equals("khong")) {
            to--;
        }
        while (to > intro && TEXT_EDGE.contains(words.word(to - 1))) {
            to--;
        }
        while (intro < to && TEXT_EDGE.contains(words.word(intro))) {
            intro++;
        }
        String text = words.text(intro, to);
        if (to == intro || text.length() > MAX_TEXT || !end && NEGATIONS.contains(words.word(to - 1))
                || NEGATIONS.contains(words.word(intro)) || !inTitle(intro, to) && hasName(intro, to)) {
            conflicts.add(text.isEmpty() ? "?" : text);
            return;
        }
        words.take(intro, to, Words.TAKEN);
        put("text", text, text);
    }

    private boolean hasName(int from, int to) {
        for (int i = from; i < to; i++) {
            if (!names.find(List.of(words.lower(i))).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Words no rule used: a part of a title or a name.
     *
     * @return whether they stand where a person must, but nobody is called that
     */
    private boolean takeRest() {
        int from = firstFree();
        boolean slot = from >= 0 && (isPersonSlot(from) || words.word(lastFree() + 1).equals("s"));
        if (!slot && from != lastFree()) {
            takeTitle();
        }
        takeNames(true);
        from = firstFree();
        if (from < 0) {
            return false;
        }
        if (slot && isName(from, lastFree() + 1)) {
            return true;
        }
        takeTitle();
        return false;
    }

    private boolean isName(int from, int to) {
        if (to - from > MAX_NAME_WORDS || !free(from, to)) {
            return false;
        }
        for (int i = from; i < to; i++) {
            String word = words.word(i);
            if (Words.known(word) || NO_NAME.contains(word) || NEGATIONS.contains(word)
                    || !Character.isLetter(word.charAt(0))) {
                return false;
            }
        }
        return true;
    }

    /** Takes the rest when it stands word for word in a title. */
    private void takeTitle() {
        int from = firstFree();
        int to = lastFree() + 1;
        if (from < 0 || found.containsKey("text")) {
            return;
        }
        boolean meaningful = false;
        for (int i = from; i < to; i++) {
            if (words.taken(i)) {
                return;
            }
            String word = words.word(i);
            meaningful |= !Words.known(word) && !NO_NAME.contains(word) && !NEGATIONS.contains(word) && word.length() > 2;
        }
        String text = words.text(from, to);
        if (meaningful && text.length() <= MAX_TEXT && inTitle(from, to)) {
            words.take(from, to, Words.TAKEN);
            found.put("text", text);
        }
    }

    /** Compares accents when the writer uses them, so the unknown person "Lan" is not found in "lần". */
    private boolean inTitle(int from, int to) {
        return facts.tasks().stream().map(task -> Words.split(task.title())).anyMatch(title -> {
            for (int start = 0; start + to - from <= title.size(); start++) {
                int same = from;
                while (same < to && Words.same(words.lower(same), title.get(start + same - from), words.accented())) {
                    same++;
                }
                if (same == to) {
                    return true;
                }
            }
            return false;
        });
    }

    private int firstFree() {
        for (int i = 0; i < words.size(); i++) {
            if (words.free(i)) {
                return i;
            }
        }
        return -1;
    }

    private int lastFree() {
        for (int i = words.size() - 1; i >= 0; i--) {
            if (words.free(i)) {
                return i;
            }
        }
        return -1;
    }
}
