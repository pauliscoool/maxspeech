use super::lists::format_lists;

pub struct GuardDecision {
    pub text: String,
    pub drift: f64,
    pub reason: &'static str,
}

pub(super) fn bare(word: &str) -> String {
    word.chars()
        .filter(|c| c.is_alphanumeric())
        .collect::<String>()
        .to_lowercase()
}

pub fn has_non_latin_script(text: &str) -> bool {
    text.chars().any(|c| c.is_alphabetic() && c as u32 > 0x024f)
}

pub fn formatting_command(text: &str) -> Option<&'static str> {
    match text
        .trim()
        .trim_end_matches(['.', '?', '!'])
        .to_lowercase()
        .as_str()
    {
        "new line" | "newline" => Some("\n"),
        "new paragraph" => Some("\n\n"),
        "insert comma" | "comma" => Some(","),
        "insert period" | "period" | "full stop" => Some("."),
        "question mark" => Some("?"),
        "exclamation mark" | "exclamation point" => Some("!"),
        _ => None,
    }
}

/// Slang Deepgram splits or mishears ("low key", "Loki"). Applied before cleanup so even
/// dictations too short for the AI come out right.
pub fn fix_slang(text: &str) -> String {
    const FIXES: &[(&str, &str)] = &[
        ("low key", "lowkey"),
        ("low-key", "lowkey"),
        ("loki", "lowkey"),
        ("high key", "highkey"),
        ("high-key", "highkey"),
        ("bald knowledge", "ball knowledge"),
        ("gall knowledge", "ball knowledge"),
        ("fall knowledge", "ball knowledge"),
        ("balmolage", "ball knowledge"),
        ("balmoulage", "ball knowledge"),
        ("mad riz", "mad rizz"),
    ];
    fix_brands(&FIXES
        .iter()
        .fold(text.to_string(), |acc, (from, to)| replace_phrase(&acc, from, to)))
}

/// Words that follow "Claude" when it is the product ("Claude Code", "Claude Opus").
const CLAUDE_NEXT: &[&str] = &["code", "opus", "sonnet", "haiku", "desktop", "cowork", "skills", "sdk"];
/// Words after which "clawed" is the verb, not the name.
const CLAWED_VERB_NEXT: &[&str] = &[
    "at", "up", "open", "through", "off", "out", "his", "her", "its", "their", "back", "into", "down", "the", "my", "your",
];
const CLAWED_VERB_PREV: &[&str] = &[
    "he", "she", "it", "they", "i", "we", "you", "who", "that", "which", "cat", "dog", "bear", "tiger", "had", "was", "were", "been", "be", "got",
];

/// Speech engines hear "Claude" as cloud/clawed/claud. Words that can only be the name are
/// fixed anywhere; "cloud"/"clawed"/"clod" only next to a Claude product word or Anthropic, so
/// real clouds stay clouds. Runs on every path (on-device and cloud), before and after the AI.
pub fn fix_brands(text: &str) -> String {
    let mut spans: Vec<(usize, usize)> = Vec::new();
    let mut start: Option<usize> = None;
    for (i, c) in text.char_indices() {
        let in_word = c.is_alphanumeric() || (c == '\'' || c == '’') && start.is_some();
        match (in_word, start) {
            (true, None) => start = Some(i),
            (false, Some(s)) => {
                spans.push((s, i));
                start = None;
            }
            _ => {}
        }
    }
    if let Some(s) = start {
        spans.push((s, text.len()));
    }
    // Only words separated by plain whitespace are neighbours ("cloud. Code" is not "cloud code").
    let neighbour = |from: usize, to: usize| -> bool { text[from..to].chars().all(char::is_whitespace) };
    let stem = |(s, e): (usize, usize)| -> (String, &str) {
        let w = &text[s..e];
        let cut = w.strip_suffix("'s").or_else(|| w.strip_suffix("’s")).map_or(w.len(), str::len);
        (w[..cut].to_lowercase(), &w[cut..])
    };
    let mut edits: Vec<(usize, usize, String)> = Vec::new();
    for (i, &(s, e)) in spans.iter().enumerate() {
        let (word, suffix) = stem((s, e));
        if !matches!(
            word.as_str(),
            "claude" | "claud" | "clawd" | "clawde" | "clode" | "cloude" | "klaud" | "klawd" | "cloud" | "clawed" | "clod" | "clyde"
        ) {
            continue;
        }
        let next = spans.get(i + 1).filter(|n| neighbour(e, n.0)).map(|&n| stem(n).0);
        let prev = i.checked_sub(1).map(|p| spans[p]).filter(|p| neighbour(p.1, s)).map(|p| stem(p).0);
        let product_next = suffix.is_empty() && next.as_deref().is_some_and(|n| CLAUDE_NEXT.contains(&n));
        let is_claude = match word.as_str() {
            "claude" | "claud" | "clawd" | "clawde" | "clode" | "cloude" | "klaud" | "klawd" => true,
            "cloud" => product_next || prev.as_deref().is_some_and(|p| p == "anthropic" || p == "anthropics"),
            "clawed" | "clod" | "clyde" => {
                product_next
                    || (word == "clawed"
                        && !next.as_deref().is_some_and(|n| CLAWED_VERB_NEXT.contains(&n))
                        && !prev.as_deref().is_some_and(|p| CLAWED_VERB_PREV.contains(&p)))
            }
            _ => false,
        };
        if !is_claude {
            continue;
        }
        edits.push((s, e, format!("Claude{suffix}")));
        if product_next {
            let (ns, ne) = spans[i + 1];
            let mut cs = text[ns..ne].chars();
            edits.push((ns, ne, cs.next().into_iter().flat_map(char::to_uppercase).chain(cs).collect()));
        }
    }
    let mut out = String::with_capacity(text.len());
    let mut at = 0;
    for (s, e, rep) in edits {
        if s < at {
            continue;
        }
        out.push_str(&text[at..s]);
        out.push_str(&rep);
        at = e;
    }
    out.push_str(&text[at..]);
    out
}

pub fn replace_phrase(text: &str, from: &str, to: &str) -> String {
    if from.is_empty() {
        return text.to_string();
    }
    let chars: Vec<char> = text.chars().collect();
    let needle: Vec<char> = from.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        let end = i + needle.len();
        if end <= chars.len()
            && (i == 0 || !chars[i - 1].is_alphanumeric())
            && (end == chars.len() || !chars[end].is_alphanumeric())
            && chars[i..end].iter().collect::<String>().to_lowercase() == from.to_lowercase()
        {
            // Keep a sentence-start capital ("Low key" -> "Lowkey"); never lowercase "GitHub".
            let sentence_start = chars[..i]
                .iter()
                .rev()
                .find(|c| !c.is_whitespace())
                .map_or(true, |c| matches!(c, '.' | '!' | '?' | '\n'));
            let mut rep = to.chars();
            match rep.next() {
                Some(c) if sentence_start && chars[i].is_uppercase() => {
                    out.extend(c.to_uppercase());
                    out.push_str(rep.as_str());
                }
                _ => out.push_str(to),
            }
            i = end;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}

/// Strong swears MaxSpeech never types. Longer forms first so `replace_phrase`
/// matches "fucking" before "fuck".
const PROFANITY_LEMMAS: &[&str] = &[
    "motherfuckers",
    "motherfucking",
    "motherfucker",
    "goddammit",
    "goddamn",
    "bullshit",
    "dickheads",
    "assholes",
    "bastards",
    "fuckers",
    "fucking",
    "fucked",
    "fucker",
    "bitches",
    "dickhead",
    "asshole",
    "bastard",
    "fucks",
    "fuck",
    "shitty",
    "shits",
    "shit",
    "bitch",
    "cunts",
    "cunt",
    "dammit",
    "damn",
    "pissed",
    "piss",
];

fn normalize_scrubbed(text: &str) -> String {
    let trailing_nl = text.ends_with('\n');
    let mut out = String::new();
    for (i, line) in text.lines().enumerate() {
        if i > 0 {
            out.push('\n');
        }
        let collapsed = line.split_whitespace().collect::<Vec<_>>().join(" ");
        out.push_str(&collapsed);
    }
    if trailing_nl {
        out.push('\n');
    }
    out
}

/// Strip whole-word profanity before paste/history. Hard gate — ASR and the
/// cleanup LLM can still hallucinate swears; this is what blocks them.
pub fn scrub_profanity(text: &str) -> String {
    let mut result = text.to_string();
    let mut lemmas: Vec<&str> = PROFANITY_LEMMAS.to_vec();
    lemmas.sort_by_key(|s| std::cmp::Reverse(s.chars().count()));
    for word in lemmas {
        result = replace_phrase(&result, word, "");
    }
    fix_brands(&normalize_scrubbed(&result))
}

pub fn expand_explicit(text: &str, dictionary: &[String], snippets: &[(String, String)]) -> String {
    let mut ordered: Vec<_> = snippets.iter().collect();
    ordered.sort_by_key(|s| std::cmp::Reverse(s.0.chars().count()));
    let mut result = text.to_string();
    for (trigger, expansion) in ordered {
        result = replace_phrase(&result, trigger, expansion);
    }
    for term in dictionary.iter().map(|s| s.trim()) {
        let glued = format!("S{term}");
        if (2..=4).contains(&term.len())
            && term.chars().all(|c| c.is_ascii_uppercase())
            && result.contains(&glued)
            && !dictionary.iter().any(|d| d.trim().eq_ignore_ascii_case(&glued))
        {
            result = unglue_plural_s(&result, term, &super::vocab::common_words());
        }
    }
    for term in dictionary.iter().filter(|s| !s.trim().is_empty()) {
        result = replace_phrase(&result, term.trim(), term.trim());
    }
    result
}

/// The on-device model can't be steered toward dictionary words and hears "agents MD" as
/// "agent SMD": the plural "s" slides onto a short acronym. Slide it back, unless the word
/// before is an everyday one ("it said SMD" stays).
fn unglue_plural_s(text: &str, acronym: &str, common: &std::collections::HashSet<String>) -> String {
    let glued = format!("S{acronym}");
    let mut out: Vec<String> = Vec::new();
    for word in text.split(' ') {
        let core = word.trim_end_matches(|c: char| !c.is_alphanumeric());
        let prev = out.last().map(String::as_str).unwrap_or("");
        if core == glued
            && prev.chars().count() >= 3
            && prev.chars().all(char::is_alphabetic)
            && !prev.ends_with(['s', 'S'])
            && !common.contains(&prev.to_lowercase())
        {
            out.last_mut().expect("prev word").push('s');
            out.push(format!("{acronym}{}", &word[core.len()..]));
        } else {
            out.push(word.to_string());
        }
    }
    out.join(" ")
}

fn weekday(word: &str) -> bool {
    matches!(
        bare(word).as_str(),
        "monday" | "tuesday" | "wednesday" | "thursday" | "friday" | "saturday" | "sunday"
    )
}

fn name(word: &str) -> bool {
    let clean = word.trim_matches(|c: char| !c.is_alphanumeric());
    clean.chars().count() >= 2
        && clean.chars().next().is_some_and(char::is_uppercase)
        && clean.chars().all(|c| c.is_alphabetic() || c == '-')
        && !matches!(
            bare(clean).as_str(),
            "i" | "the"
                | "so"
                | "send"
                | "meet"
                | "lets"
                | "please"
                | "we"
                | "you"
                | "it"
                | "this"
                | "that"
        )
}

fn self_correct(text: &str) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    let normalized: Vec<String> = words.iter().map(|w| bare(w)).collect();
    let markers: &[&[&str]] = &[
        &["oh", "no", "i", "meant"],
        &["sorry", "i", "meant"],
        &["wait", "i", "meant"],
        &["i", "meant"],
        &["i", "mean"],
        &["no", "wait"],
        &["wait", "no"],
        &["wait", "actually"],
        &["actually"],
    ];
    for i in (0..words.len()).rev() {
        let Some(marker) = markers.iter().find(|m| {
            i + m.len() < words.len()
                && normalized[i..i + m.len()]
                    .iter()
                    .map(String::as_str)
                    .eq(m.iter().copied())
        }) else {
            continue;
        };
        if markers.iter().any(|longer| {
            longer.len() > marker.len()
                && i >= longer.len() - marker.len()
                && normalized[i - (longer.len() - marker.len())..i + marker.len()]
                    .iter()
                    .map(String::as_str)
                    .eq(longer.iter().copied())
        }) {
            continue;
        }
        if i == 0 {
            continue;
        }
        let replacement = &words[i + marker.len()..];
        let prefix = self_correct(&words[..i].join(" "));
        let mut before: Vec<String> = prefix.split_whitespace().map(str::to_string).collect();
        if marker.len() == 1
            && !before.last().is_some_and(|w| {
                bare(w).chars().any(|c| c.is_ascii_digit())
                    || matches!(bare(w).as_str(), "am" | "pm")
            })
        {
            return text.to_string();
        }
        let mut target = None;
        if replacement.len() == 1 {
            let rep = replacement[0];
            if weekday(rep) {
                let candidates: Vec<usize> = before
                    .iter()
                    .enumerate()
                    .filter(|(_, w)| weekday(w))
                    .map(|(i, _)| i)
                    .collect();
                if candidates.len() == 1 {
                    target = Some(candidates[0]);
                }
            } else if name(rep) {
                let candidates: Vec<usize> = before
                    .iter()
                    .enumerate()
                    .filter(|(_, w)| name(w) && !weekday(w))
                    .map(|(i, _)| i)
                    .collect();
                if candidates.len() == 1 {
                    target = Some(candidates[0]);
                }
            } else if bare(rep).chars().any(|c| c.is_ascii_digit()) {
                let candidates: Vec<usize> = before
                    .iter()
                    .enumerate()
                    .filter(|(_, w)| bare(w).chars().any(|c| c.is_ascii_digit()))
                    .map(|(i, _)| i)
                    .collect();
                if candidates.len() == 1 {
                    target = Some(candidates[0]);
                }
            }
            if let Some(target) = target {
                let punctuation: String = before[target]
                    .chars()
                    .rev()
                    .take_while(|c| matches!(c, '.' | '?' | '!'))
                    .collect::<Vec<_>>()
                    .into_iter()
                    .rev()
                    .collect();
                before[target] = format!(
                    "{}{punctuation}",
                    rep.trim_end_matches(['.', '?', '!', ','])
                );
                return before.join(" ");
            }
        }
        if replacement.len() == 2
            && matches!(bare(replacement[1]).as_str(), "am" | "pm")
            && bare(replacement[0]).chars().all(|c| c.is_ascii_digit())
        {
            let candidates: Vec<usize> = before
                .windows(2)
                .enumerate()
                .filter(|(_, pair)| {
                    matches!(bare(&pair[1]).as_str(), "am" | "pm")
                        && bare(&pair[0]).chars().all(|c| c.is_ascii_digit())
                })
                .map(|(i, _)| i)
                .collect();
            if candidates.len() == 1 {
                let target = candidates[0];
                before.splice(
                    target..target + 2,
                    replacement.iter().map(|w| w.to_string()),
                );
                return before.join(" ");
            }
        }
        // A repeated clause identifies its span; never delete an arbitrary suffix.
        if replacement.len() >= 3 && before.len() >= replacement.len() {
            let start = before.len() - replacement.len();
            let old = &before[start..];
            if old[1..]
                .iter()
                .map(|w| bare(w))
                .eq(replacement[1..].iter().map(|w| bare(w)))
                && name(&old[0])
                && name(replacement[0])
            {
                before.truncate(start);
                before.extend(replacement.iter().map(|w| w.to_string()));
                return before.join(" ");
            }
        }
        return text.to_string();
    }
    text.to_string()
}

fn remove_hesitations(text: &str) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    let mut out = Vec::new();
    for (i, word) in words.iter().enumerate() {
        let literal = word.contains(['"', '\'', '`'])
            || *word == word.to_uppercase()
            || (i > 0
                && matches!(
                    bare(words[i - 1]).as_str(),
                    "a" | "the"
                        | "word"
                        | "words"
                        | "say"
                        | "said"
                        | "says"
                        | "spell"
                        | "typed"
                        | "literal"
                        | "named"
                        | "called"
                ));
        if !literal && matches!(bare(word).as_str(), "um" | "uh" | "umm" | "uhh") {
            continue;
        }
        // A hyphenated partial word is a stutter; repeated complete words may be emphasis.
        if word.ends_with('-') && i + 1 < words.len() {
            let prefix = bare(word);
            if !prefix.is_empty()
                && prefix.len() <= 2
                && bare(words[i + 1]).starts_with(&prefix)
                && words[i + 1]
                    .trim_end_matches(['.', ',', '?', '!'])
                    .chars()
                    .all(char::is_alphabetic)
                && bare(words[i + 1]).len() > prefix.len() + 1
            {
                continue;
            }
        }
        out.push(*word);
    }
    out.join(" ")
}

fn spoken_format(text: &str) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < words.len() {
        let first = bare(words[i]);
        let second = words.get(i + 1).map(|w| bare(w)).unwrap_or_default();
        let literal = words[i].contains(['"', '\'', '`'])
            || (i > 0
                && matches!(
                    bare(words[i - 1]).as_str(),
                    "a" | "the"
                        | "about"
                        | "word"
                        | "words"
                        | "phrase"
                        | "says"
                        | "said"
                        | "say"
                        | "named"
                        | "not"
                        | "dont"
                        | "never"
                        | "avoid"
                        | "without"
                        | "explain"
                        | "discuss"
                        | "discussed"
                ))
            || words.get(i + 2).is_some_and(|w| {
                matches!(
                    bare(w).as_str(),
                    "command" | "commands" | "syntax" | "means" | "symbol" | "character"
                )
            });
        let command = if !literal {
            match (first.as_str(), second.as_str()) {
                ("new", "paragraph") => Some("\n\n"),
                ("new", "line") => Some("\n"),
                ("question", "mark") if i + 2 == words.len() => Some("?"),
                ("exclamation", "mark") if i + 2 == words.len() => Some("!"),
                ("insert", "comma") => Some(","),
                ("insert", "period") => Some("."),
                _ => None,
            }
        } else {
            None
        };
        if let Some(mark) = command {
            out = out.trim_end().to_string();
            out.push_str(mark);
            i += 2;
        } else {
            if !out.is_empty() && !out.ends_with('\n') {
                out.push(' ');
            }
            out.push_str(words[i]);
            i += 1;
        }
    }
    out
}

fn render_surface(text: &str, tone: &str) -> String {
    let mut out = String::new();
    let mut sentence_start = true;
    for c in text.chars() {
        if c.is_alphabetic() {
            if sentence_start && tone != "casual" {
                out.extend(c.to_uppercase());
            } else {
                out.push(c);
            }
            sentence_start = false;
        } else {
            out.push(c);
            if matches!(c, '.' | '!' | '?' | '\n') {
                sentence_start = true;
            } else if c.is_numeric() {
                sentence_start = false;
            }
        }
    }
    let s = out.trim_end();
    if s.is_empty() {
        return String::new();
    }
    let last = s.chars().last().unwrap();
    if matches!(last, ',' | ';') {
        let stem = s[..s.len() - 1].trim_end();
        return if tone == "casual" {
            stem.to_string()
        } else {
            format!("{stem}.")
        };
    }
    if tone != "casual"
        && !s.contains('\n')
        && last.is_alphanumeric()
        && s.split_whitespace().count() >= 3
    {
        return format!("{s}.");
    }
    s.to_string()
}

/// Speech recognition writes a pause as "..." ("it should trans... like"). Join it with a comma
/// mid-sentence and end the sentence at the end, same as prompt rule 9 and Android
/// `LocalCleanup.tidyDictationDots`. Dots not after a word (".md", "...") are left alone.
pub fn tidy_dots(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < chars.len() {
        let run_end = if chars[i] == '…' {
            i + 1
        } else if chars[i] == '.' && chars.get(i + 1) == Some(&'.') {
            let mut j = i;
            while j < chars.len() && chars[j] == '.' {
                j += 1;
            }
            j
        } else {
            out.push(chars[i]);
            i += 1;
            continue;
        };
        if !out.chars().last().is_some_and(|c| c.is_alphanumeric()) {
            out.extend(&chars[i..run_end]);
            i = run_end;
            continue;
        }
        let mut k = run_end;
        while k < chars.len() && chars[k].is_whitespace() {
            k += 1;
        }
        if k == chars.len() {
            out.push('.');
            i = k;
        } else if k > run_end && chars[k].is_alphanumeric() {
            out.push_str(", ");
            let word: String = chars[k..].iter().take_while(|c| !c.is_whitespace()).collect();
            let keep_cap = word == "I" || word.starts_with("I'");
            if keep_cap {
                out.push(chars[k]);
            } else {
                out.extend(chars[k].to_lowercase());
            }
            i = k + 1;
        } else {
            out.extend(&chars[i..run_end]);
            i = run_end;
        }
    }
    out
}

pub fn local_cleanup(text: &str, tone: &str, english: bool) -> String {
    if has_non_latin_script(text) {
        return text.trim().to_string();
    }
    if !english {
        return tidy_dots(text.trim());
    }
    let text = &tidy_dots(text);
    if let Some(command) = formatting_command(text) {
        return command.to_string();
    }
    let lines: Vec<String> = text
        .lines()
        .map(|line| remove_hesitations(&self_correct(line)))
        .collect();
    let formatted: Vec<String> = lines
        .iter()
        .map(|line| super::numbers::digits(&spoken_format(line)))
        .collect();
    render_surface(&format_lists(&formatted.join("\n")), tone)
}

fn tokens(text: &str) -> Vec<String> {
    text.split_whitespace()
        .map(bare)
        .filter(|s| !s.is_empty() && !matches!(s.as_str(), "um" | "uh" | "umm" | "uhh"))
        .collect()
}

pub fn guard_output(local: &str, candidate: &str) -> GuardDecision {
    let a = tokens(local);
    let b = tokens(candidate);
    if a == b {
        let reason = if candidate.trim().to_lowercase() == local.trim().to_lowercase() {
            "accepted"
        } else {
            "surface_difference"
        };
        return GuardDecision {
            text: local.to_string(),
            drift: 0.0,
            reason,
        };
    }
    let mut row: Vec<usize> = (0..=b.len()).collect();
    for (i, left) in a.iter().enumerate() {
        let mut diagonal = row[0];
        row[0] = i + 1;
        for (j, right) in b.iter().enumerate() {
            let previous = row[j + 1];
            row[j + 1] = (row[j] + 1)
                .min(previous + 1)
                .min(diagonal + usize::from(left != right));
            diagonal = previous;
        }
    }
    let drift = row[b.len()] as f64 / a.len().max(1) as f64;
    // Exact rendering also prevents network timing from changing punctuation across platforms.
    let reason = if candidate.trim().is_empty() && !local.trim().is_empty() {
        "empty"
    } else if a != b {
        "lexical_drift"
    } else if candidate.trim().to_lowercase() != local.trim().to_lowercase() {
        "surface_difference"
    } else {
        "accepted"
    };
    GuardDecision {
        text: local.to_string(),
        drift,
        reason,
    }
}

#[cfg(test)]
mod scrub_tests {
    use super::scrub_profanity;

    #[test]
    fn flip_is_unchanged() {
        assert_eq!(scrub_profanity("flip"), "flip");
        assert_eq!(scrub_profanity("Please flip that."), "Please flip that.");
    }

    #[test]
    fn strips_fuck_and_inflections() {
        assert_eq!(scrub_profanity("fuck"), "");
        assert_eq!(scrub_profanity("Fucking hell"), "hell");
        assert_eq!(scrub_profanity("What the fuck was that"), "What the was that");
        assert_eq!(scrub_profanity("I fucked up"), "I up");
    }

    #[test]
    fn respects_word_boundaries() {
        // "class" must not match "ass"; "scaffold" must not match "fuck" substrings.
        assert_eq!(scrub_profanity("class scaffold"), "class scaffold");
        assert_eq!(scrub_profanity("hello, FUCK!"), "hello, !");
    }

    #[test]
    fn idempotent() {
        let once = scrub_profanity("this fucking shit");
        assert_eq!(scrub_profanity(&once), once);
        assert_eq!(once, "this");
    }
}

#[cfg(test)]
mod slang_tests {
    use super::{fix_brands, fix_slang};

    #[test]
    fn fixes_claude_everywhere() {
        for (heard, want) in [
            ("I use cloud code every day", "I use Claude Code every day"),
            ("Clawed code is great", "Claude Code is great"),
            ("clawed Code is great", "Claude Code is great"),
            ("ask claud to fix it", "ask Claude to fix it"),
            ("Clawed said no", "Claude said no"),
            ("I asked clawed to help", "I asked Claude to help"),
            ("cloud opus and cloud sonnet", "Claude Opus and Claude Sonnet"),
            ("anthropic cloud is smart", "anthropic Claude is smart"),
            ("claude's code is good", "Claude's code is good"),
            ("cloud, code later", "cloud, code later"),
            ("Claude code", "Claude Code"),
        ] {
            assert_eq!(fix_brands(heard), want, "{heard}");
        }
    }

    #[test]
    fn leaves_real_clouds_and_claws_alone() {
        for same in [
            "the cloud storage is full",
            "move it to the cloud",
            "the cat clawed at the door",
            "she clawed her way up",
            "a clod of dirt",
            "cloud computing code",
            "upload the code to cloud",
        ] {
            assert_eq!(fix_brands(same), same);
        }
    }

    #[test]
    fn joins_lowkey() {
        assert_eq!(fix_slang("Low key fire."), "Lowkey fire.");
        assert_eq!(fix_slang("I Loki want it, high-key need it"), "I lowkey want it, highkey need it");
        assert_eq!(fix_slang("bro I loki forgot"), "bro I lowkey forgot");
        assert_eq!(fix_slang("a lowkey day"), "a lowkey day");
        assert_eq!(fix_slang("My app knows bald knowledge."), "My app knows ball knowledge.");
        assert_eq!(fix_slang("Fall is here, he is bald, common knowledge"), "Fall is here, he is bald, common knowledge");
    }
}

#[cfg(test)]
mod dots_tests {
    use super::{local_cleanup, tidy_dots};

    #[test]
    fn pause_dots_become_a_comma_or_period() {
        assert_eq!(
            tidy_dots("it should trans... Like, listen to me"),
            "it should trans, like, listen to me"
        );
        assert_eq!(tidy_dots("I was going to… I mean no"), "I was going to, I mean no");
        assert_eq!(tidy_dots("and then..."), "and then.");
        assert_eq!(tidy_dots("open project.md now"), "open project.md now");
        assert_eq!(tidy_dots("... okay"), "... okay");
        assert_eq!(tidy_dots("version 1..2"), "version 1..2");
    }

    #[test]
    fn local_cleanup_has_no_ellipses() {
        let out = local_cleanup("Like, it said to have it where if I'm holding the keys, then it should trans... Like, listen to me.", "default", true);
        assert!(!out.contains("..."), "{out}");
    }
}

#[cfg(test)]
mod offline_text_tests {
    use super::{fix_slang, local_cleanup};

    #[test]
    fn parakeet_raw_text_gets_cleaned_locally() {
        let raw = "Um so I was thinking we could um eat on Tuesday, no wait, Wednesday at 3 to go over the new update for the mobile app and then grab some lunch.";
        let out = local_cleanup(&fix_slang(raw), "default", true);
        println!("{out}");
        assert!(!out.to_lowercase().contains(" um "), "{out}");
    }

    #[test]
    fn claude_survives_the_whole_on_device_path() {
        for (raw, want) in [
            ("clawed code is really good for this", "Claude Code is really good"),
            ("Um, I asked cloud code to fix the bug.", "asked Claude Code to fix"),
            ("Can you ask clawed to review it", "ask Claude to review"),
            ("the cloud storage is full", "cloud storage is full"),
        ] {
            let out = local_cleanup(&fix_slang(raw), "default", true);
            assert!(out.contains(want), "{raw} -> {out}");
        }
    }
}
