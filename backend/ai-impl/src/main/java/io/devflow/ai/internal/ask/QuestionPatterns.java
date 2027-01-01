package io.devflow.ai.internal.ask;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The phrases {@link QuestionRules} understands, written without accents and matched against whole words of
 * {@link Words}. A taken word reads {@code |}, a person {@code @p} and a skipped filler {@code _}.
 */
final class QuestionPatterns {
    private static final String I = "(?:@me|toi|minh|em)";
    private static final String TASK = "(?:viec|task|tasks|cards|tickets|issues)";
    /** "tới" stays apart from "tôi". */
    private static final String AHEAD = "(?:toi|tới|sap toi|sap tới|nua)";
    private static final String WAIT = "(?:cho|chờ)";
    private static final String DONE = "(?:xong|hoan thanh|hoan tat)";
    private static final String DO = "(?:lam|phu trach|nhan|giu|xu ly|dam nhan|thuc hien)";
    private static final String DUE = "(?:(?:co |den |toi |tới |dang )*(?:han chot|han|deadline)(?: la| vao| trong|"
            + " ngay)*"
            + "|(?:due|due in|due by|due within|due during))";

    private static final String NAME_WORD = "(?!(?:dang|de|da|can|phai|nao|duoc) )[^ |_]+";
    static final Pattern REVIEWERS = words("(?<=[^ ] )(?:" + WAIT + "|đợi|doi|mời|nho|nhờ|can)(?: "
            + NAME_WORD + "){1,3} (?:review|duyet|approve)"
            + "|(?<!cua )" + I + "(?: dang)?(?: can| phai)+ (?:review|duyet|approve)"
            + "|(?:nguoi|ai|who)(?: dang| is| s| se| should| can)* (?:review|reviewing|reviews|duyet|approve)"
            + "|(?:waiting|pending|need|needs|awaiting)(?: for| on)? (?:my|me|[^ |_]+ s)(?: to)? "
            + "(?:review|approval|approve)"
            + "|waiting (?:for|on)(?: [^ |_]+){1,3} to (?:review|approve)"
            + "|(?:i|me) (?:need|needs|have|should)(?: to)? (?:review|approve)|should i (?:review|approve)"
            + "|review requests?|requested reviews?|reviewers?");

    static final Pattern CHANGES = words("(?:co )?(?:nhung |cai )?gi (?:la )?(?:dang |vua |da )*"
            + "(?:moi|thay doi|xay ra)(?: nhat)?|(?:co )?(?:nhung |cac )?(?:thay doi|cap nhat|tin)(?: nao| gi)?(?:"
            + " moi)?"
            + "(?: nhat)?|(?:what|whats|what s|what is|anything|what are the)(?: has| have| is)? "
            + "(?:new|changed|happened|changes)|(?:show |list )?(?:the )?(?:recent |latest )?(?:changes|updates)");
    static final Pattern CHANGES_REST = words("(?:trong |tu |in |during |over |since )?(?:the )?(?:tuan nay|"
            + "tuan qua|7 ngay (?:qua|gan day|vua qua)|may ngay (?:qua|nay)|gan day|hom nay|hom qua|vua qua|this week|"
            + "last 7 days|past week|last few days|recently|lately|today|yesterday)|da|vua|moi|latest|recent|thay doi|"
            + "sprint(?: nay| hien tai)?|(?:this|current) sprint");

    static final Pattern JUDGEMENT = words("(?:xong |hoan thanh |ve dich )?kip(?: tien do| han| deadline| xong"
            + "| hoan thanh| ve dich)*|dung (?:han|tien do|deadline)(?= (?:khong|hay khong|chu|chua) )"
            + "|(?:bi )?tre tien do(?= khong )|on track|on schedule"
            + "|(?:in|on) time|make it(?: in time| on time)?|(?:finish|done|complete|finished|completed)(?: it| the"
            + " sprint| this sprint"
            + "| everything| all)?(?: on| in) time|(?:meet|make|hit) the deadline"
            + "|will (?:we|it|this|the sprint|this sprint|the project|the team) (?:be )?(?:finish|done|finished)");
    static final Pattern SPRINT_DONE = words("(?:da |sap )?" + DONE + " chua");
    static final Pattern JUDGEMENT_REST = words("sprint(?: nay| hien tai)?|(?:the )?(?:this |current )"
            + "sprint|(?:chung |nhom |doi )(?:ta|toi|minh|@me)?|nhom|doi|(?:the )?team|we|us|our|it|can|time|in time"
            + "|on time|lieu|se|lam|xong|het|"
            + DONE + "|khong|chua|chu|hay khong|on|in|finish|going to|gonna|able to|will|be|by the end|"
            + "(?:the )?(?:whole )?project|everything|to");

    static final Pattern FOLLOW_UP = Pattern.compile("(?<=^ )(?:(?:the|vay)(?: the)?(?: thi)? con(?! bao nhieu| may)"
            + "|con(?! bao nhieu| may| viec| gi| lai| nhung| cac| ai| nao| task| cong viec)|(?:and )?(?:what|how) about"
            + "|and|va)(?= )|(?<=^ )con(?= .{1,200} thi sao $)");

    static final Pattern START = Pattern.compile("(?<=^ )(?:(?:hay |vui long |lam on |giup |please |can you "
            + "|could you )*(?:(?:cho|giup) " + I + "(?: xem| biet| hoi)*|(?:show|give|tell|list|find|get)(?: me| us)?"
            + "|liet ke|tim|xem)|the(?= nao )|" + I + " (?:muon|can) (?:xem|biet|tim|hoi)"
            + "|i (?:want|need|would like|d like) to (?:see|know)|let me (?:see|know))(?= )");
    /** After "list" or "liệt kê" this may only be politeness, so it is not read as the caller's tasks. */
    static final Pattern FOR_ME = words("(?:for me|cho " + I + ")(?! (?:xem|biet) )");
    static final Pattern END = Pattern.compile("(?<= )(?:(?:hay )?khong|khong (?:a|nhi|vay)|or not|voi)(?= $)");
    static final Pattern EVERYTHING = words("(?:tat ca|toan bo|mọi|all|every|bao nhieu|how many|danh sach)"
            + "(?: (?:cac|nhung|the|of|my|cong))* " + TASK);

    static final Pattern NEXT_SPRINT = words("sprint (?:sau|toi|tới|ke tiep|tiep theo|tiep|ke)"
            + "|(?:the )?(?:next|upcoming) sprint");
    static final Pattern THIS_SPRINT = words("sprint(?: nay| hien tai| hien nay| dang chay)"
            + "|(?:the )?(?:this|current|active) sprint|sprint");

    static final Pattern LABEL = Pattern.compile("nhan|label|labels|labelled|labeled|tag|tags|tagged");
    static final Pattern KEY = Pattern.compile("t(?:-0*(\\d{1,9})|0*(\\d{2,9}))");
    static final Pattern QUOTED = Pattern.compile("[\"“”„«»]([^\"“”„«»]{1,100})[\"“”„«»]");
    static final Pattern QUOTED_NAME = Pattern.compile(".*(?:^| )(?:nhan|labels?|tags?|labelled|labeled|tagged"
            + "|sprint|cua|cho|of|to|for)", Pattern.DOTALL);
    static final Pattern ABOUT = words("ve|lien quan (?:den|toi|tới)|co (?:chu|tu)|(?:co )?tieu de"
            + "(?: co| la)*|about|related to|regarding|concerning|mentioning|containing|titled");
    static final Pattern ABOUT_QUOTED = words("(?:ve|lien quan (?:den|toi|tới)|co (?:chu|tu)|(?:co )?"
            + "tieu de(?: co| la)*|about|related to|regarding|concerning|mentioning|containing|titled)(?= \\|)");
    static final Set<String> TEXT_EDGE = Set.of("nao", "gi", "vay", "a", "nhe", "thi", "sao", "va", "and", "cua",
            "that", "are", "is", "which", "dang", "nhung", "cac", "please", "viec", "the", "tasks", "task", "ma", "con",
            "co", "la", "trong", "in");
    static final Set<String> NEGATIONS = Set.of("khong", "chua", "hoac", "hay", "tru", "ngoai", "not", "or",
            "except", "but", "without", "no");

    /** What stands around a person: "của Bảo", "giao cho bạn Bảo", "Bảo's", "Bảo phụ trách". */
    static final Pattern AROUND_PERSON = words("(?:(?:duoc |dang |da )*giao cho |(?<!dang )cho |cua |do "
            + "|assigned to |owned by |of |for |(?<=(?:done|completed|finished|handled) )by )?(?:anh |chi |chị |ban "
            + "|bạn )?@p(?: @p)*(?: s)?"
            + "(?: " + DO + ")?");
    static final Pattern THE_CALLER = words("(?:(?:duoc |dang |da )*giao cho |cua |do |assigned to "
            + "|of |for )?"
            + "(?:@me|toi|em)(?: " + DO + ")?|(?<!cua )(?:(?:assigned to |of |for )?(?:my|me|mine|i m|i am|i))");
    static final Set<String> HONORIFICS = Set.of("anh", "chi", "chị", "ban", "bạn");
    static final Set<String> FINISHED = Set.of("done", "completed", "finished", "handled");
    static final Pattern PR = words("prs?");
    /** "Việc đã giao cho Bảo tuần này": the time is not the due date. */
    static final Pattern WAS_ASSIGNED = words("(?:da|vua|moi)(?: duoc)? giao");
    static final Pattern ENGLISH = words("of|the|is|are|what|which|show|to|for|by|does|has");

    /** Words that are no name even when nothing else explains them. */
    static final Set<String> NO_NAME = Set.of("yesterday", "today", "tomorrow", "last", "next", "this", "week",
            "month", "year", "day", "days", "team", "project", "sprint", "board", "backlog", "everyone", "anyone",
            "someone", "us", "our", "your", "their", "his", "her", "them", "all", "not", "or", "and", "but", "the",
            "release", "hom", "mai", "thang", "nam", "khach", "hang", "sep");

    record Rule(Pattern words, String field, String value) {
    }

    private static Rule rule(String field, String value, String words) {
        return new Rule(words(words), field, value);
    }

    /** Asks what somebody is doing, so "today" is no due date in it. */
    static final Pattern WHAT_IS_DONE = words("(?:lam|xu ly) (?:nhung )?(?:viec |cai )?gi|what .{1,60}(?:working on|doing)");

    /** Values that need the rest of the question before they mean something. */
    static final String WEEK = "@week";
    static final String TODAY = "@today";
    static final String PAST = "@past";

    /** Outside one certain sprint is not outside every sprint. */
    private static final String NOT_ONE = "(?! (?:nay|hien|dang|sau|toi|tới|ke|tiep|\\d+) )";

    /** Order matters: a longer phrase stands before the phrase it contains. */
    static final List<Rule> BEFORE_SPRINTS = List.of(
            rule(null, null, "giup " + I + "|cho " + I + " (?:xem|biet)"
                    + "|(?:is|are) \\| (?:done|finished|completed)(?: yet)?|the con|con(?= .{1,200} thi sao )"
                    + "|(?:what|how) about|bao nhieu|how many"),
            rule("assignee", FilterEngine.NOBODY, "(?:van )?chua(?: duoc| ai)?(?: giao| phan cong)"
                    + "(?: cho)?(?: ai| nguoi nao| nguoi lam)?"
                    + "|(?:van )?(?:chua|khong)(?: co)? (?:ai|nguoi)(?: nao)?(?: " + DO + ")?"
                    + "|unassigned|not (?:yet )?assigned(?: to (?:anyone|anybody|someone))?"
                    + "|(?:with no|without an|without|no) (?:assignees?|owners?)"
                    + "|(?:nobody|no one)(?: is| has)?(?: working on| assigned| taken| picked up| owns)?"),
            rule(null, null, "(?:da |dang |duoc )*giao cho ai|ai (?:dang |se |da )*(?:duoc giao|" + DO + ")"
                    + "|who (?:is |s |are )?(?:working on|doing|handling|has|owns|responsible for)"),
            rule("sprint", FilterEngine.NOBODY, "(?:dang |nam |o )*ngoai (?:cac )?sprint" + NOT_ONE
                    + "|(?:chua|khong)(?: co| vao| thuoc| nam| xep| duoc xep| trong| o)* sprint(?: nao)?" + NOT_ONE
                    + "|(?:trong |o |in )?(?:the )?backlog"
                    + "|(?:not in|outside of|outside|without|no|out of)(?: a| any)? sprints?" + NOT_ONE));
    static final List<Rule> RULES = List.of(
            rule("due", "NONE", "(?:khong|chua)(?: co| dat| duoc dat| gan)* (?:ngay )?(?:han chot|han|deadline)"
                    + "|(?:with no|without a|without any|without|no) (?:due dates?|deadlines?)"),
            rule("due", "SOON", "(?:dang )?sap (?:den han|toi han|tới han|het han|qua han|tre han|den deadline)"
                    + "|(?:" + DUE + " )?(?:trong )?(?:vong )?(?:3|ba) ngay " + AHEAD
                    + "|" + DUE + " (?:3|ba) ngay|due soon|upcoming(?: deadlines?)?"
                    + "|(?:due )?(?:in |within |for |over )?(?:the )?next (?:3|three) days"
                    + "|(?:due )?(?:in|within) (?:3|three) days"),
            rule("due", "TODAY", "(?:dang |se )?het han (?:hom nay|today)"),
            rule("due", "OVERDUE", "(?:dang |da |bi )*(?:qua han|tre han|tre deadline|qua deadline|het han|tre)"
                    + "|overdue|over due|past due|late|past (?:the |their |its )?(?:due date|deadline)"),
            rule("due", "TODAY", DUE + " (?:hom nay|today)"),
            rule("due", "THIS_WEEK", DUE + " (?:tuan nay|this week)"),
            rule(TODAY, TODAY, "(?:trong |ngay |for )?(?:hom nay|today)"),
            rule(WEEK, WEEK, "(?:trong |in |during |for )?(?:tuan nay|this week)"),
            rule(PAST, PAST, "(?:trong |in |over |during )?(?:vong )?(?:the )?(?:tuan qua|7 ngay (?:qua|gan day|vua"
                    + " qua)"
                    + "|gan day|last (?:7|seven) days|past week|recently|lately)"),

            rule("code", "CI_FAILED", "(?:bi |dang |co )*(?:loi|hong|fail|failed|failing|broken) (?:o )?"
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
                    + "|(?:can phai|can|phai) lam|have to do|need to do|(?:van )?(?:dang do dang|do dang|dang do"
                    + "|dang mo|chua dong"
                    + "|con lai|con ton|ton dong)|con (?:nhung |lai )?gi|con(?= (?:(?:may|nhung|cac|cong|\\|) )*"
                    + TASK + " )"
                    + "|(?:not|isn t|aren t|hasn t been|haven t been|not been)(?: yet)? (?:done|finished|completed"
                    + "|complete)"
                    + "(?: yet)?|unfinished|incomplete|uncompleted|outstanding|remaining|left"),
            rule("status", "TODO", "chua (?:duoc )?(?:bat dau|lam|dong den|dung den)|not (?:yet )?started(?: yet)?"
                    + "|unstarted|to do|"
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

    static final Pattern THIS_BOARD = words("board nay|(?:the )?(?:this|current) board");
    static final Pattern WORKSPACE = words("(?:ca |toan |toan bo |the |this |whole |entire )*workspace(?: nay)?");
    static final Pattern FILLERS = words("nhung|cac|cong viec|viec|task|tasks|cards?|tickets?|items|ones?|nao|gi|cua"
            + "|dang|co|la"
            + "|may(?= (?:" + TASK + "|cong) )|trong|o|thuoc|tren|liet ke|danh sach|tim|xem|con|thi sao|ra sao|thi"
            + "|va|ai|duoc|vay|nhi|nhe|a|ạ|roi"
            + "|nguoi nao|tat ca|toan bo|mọi|het|tong so|so luong|so|hien tai|hien nay|hien gio|bay gio|hien|giup"
            + "|(?:cho |cua |trong |toan |ca )*(?:du an(?: nay)?|board)|(?:this |the |whole )*project|nhiem vu"
            + "|the(?! (?:nao|_) )|an|of|in|on|for|what|which|who|whose|is|are|there|any|all|every|that|have|has|do"
            + "|does|show|list"
            + "|find|get|and|with|currently|now|still|please|s|re|am|ma|anything|everything|assigned to|assigned"
            + "|giao cho|number|count|total|been|was|were");

    private QuestionPatterns() {
    }

    static Pattern words(String words) {
        return Words.pattern(words);
    }
}
