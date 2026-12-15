//! Spoken lists ("step one… step two…", "first… second…", "bullet point…", "I need eggs, milk and
//! bread") to one item per line. Android `ListFormatter.kt` is the same code in Kotlin; both must
//! pass `shared/dictation/lists_golden.json`.

use super::faithful::bare;

#[derive(Clone, Copy, PartialEq)]
enum Kind {
    Step,
    Number,
    Bullet,
    Ordinal,
    Digit,
    Cardinal,
}

const KINDS: [Kind; 6] = [
    Kind::Step,
    Kind::Number,
    Kind::Bullet,
    Kind::Ordinal,
    Kind::Digit,
    Kind::Cardinal,
];

const CARDINALS: [&str; 12] = [
    "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
    "twelve",
];
const ORDINALS: [&str; 10] = [
    "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth",
];

/// "the first", "between step one": the marker belongs to a sentence, it does not start an item.
const NOT_BEFORE: &[&str] = &[
    "a", "an", "the", "this", "that", "my", "your", "his", "her", "our", "their", "its", "every",
    "each", "in", "on", "at", "to", "for", "from", "of", "by", "with", "after", "before",
    "between", "until", "is", "was", "are", "no", "not", "into", "about", "than", "other", "one",
];
/// "step one is done", "first place": same, seen from the word after.
const NOT_AFTER: &[&str] = &[
    "is", "was", "are", "were", "isnt", "wasnt", "of", "has", "had", "will", "would", "should",
    "took", "takes", "went", "goes", "points",
];
const NOT_AFTER_ORDINAL: &[&str] = &[
    "place", "time", "week", "day", "month", "year", "one", "ones", "name", "thing", "person",
    "part", "half", "floor", "grade", "class", "try", "round", "quarter", "step",
];
/// An enumerated thing never starts like this; a clause does.
const NOT_ITEM_START: &[&str] = &[
    "to", "i", "im", "you", "we", "he", "she", "they", "it", "its", "that", "this", "which",
    "but", "so", "because", "if", "when", "then", "not", "is", "are", "was", "please",
];
const INTRO_FILLERS: &[&str] = &[
    "ok", "okay", "so", "alright", "well", "and", "then", "um", "uh",
];

fn is_bare(word: &str, list: &[&str]) -> bool {
    list.contains(&bare(word).as_str())
}

fn ends_with_any(word: &str, marks: &[char]) -> bool {
    word.ends_with(marks)
}

fn has_pause(word: &str) -> bool {
    ends_with_any(word, &[',', '.', ';', ':', '!', '?'])
}

fn ends_sentence(word: &str) -> bool {
    // "p.m." and "J." do not end a sentence.
    ends_with_any(word, &['!', '?'])
        || (word.ends_with('.')
            && !word[..word.len() - 1].contains('.')
            && (word.len() > 2 || word.starts_with(|c: char| c.is_ascii_digit())))
}

fn is_number(word: &str, n: usize) -> bool {
    let w = bare(word);
    w == n.to_string() || CARDINALS.get(n - 1).is_some_and(|c| *c == w)
}

struct Marker {
    at: usize,
    content: usize,
    paused: bool,
    last: bool,
}

/// The `n`th marker of this kind at word `i`, if there is one.
fn marker_at(kind: Kind, words: &[&str], i: usize, n: usize) -> Option<Marker> {
    let boundary =
        i == 0 || has_pause(words[i - 1]) || is_bare(words[i - 1], &["and", "then", "so", "next"]);
    if i > 0 && !has_pause(words[i - 1]) && is_bare(words[i - 1], NOT_BEFORE) {
        return None;
    }
    let word = |k: usize| words.get(k).copied().unwrap_or("");
    let mut last = false;
    let mut content = match kind {
        Kind::Step => {
            let k = if bare(word(i + 1)) == "number" { i + 2 } else { i + 1 };
            (bare(words[i]) == "step" && is_number(word(k), n)).then_some(k + 1)?
        }
        Kind::Number => (bare(words[i]) == "number" && is_number(word(i + 1), n)).then_some(i + 2)?,
        Kind::Bullet => {
            if bare(words[i]) != "bullet" {
                return None;
            }
            if bare(word(i + 1)) == "point" {
                i + 2
            } else if boundary {
                i + 1
            } else {
                return None;
            }
        }
        Kind::Ordinal => {
            let w = bare(words[i]);
            let nth = ORDINALS
                .get(n - 1)
                .is_some_and(|o| w == *o || w == format!("{o}ly"));
            last = n > 2 && boundary && matches!(w.as_str(), "lastly" | "finally");
            if !nth && !last {
                return None;
            }
            match (bare(word(i + 1)).as_str(), bare(word(i + 2)).as_str()) {
                ("of", "all") if n == 1 => i + 3,
                ("off", _) if n == 1 => i + 2,
                _ => i + 1,
            }
        }
        Kind::Digit => {
            (words[i] == format!("{n}.") || words[i] == format!("{n})")).then_some(i + 1)?
        }
        Kind::Cardinal => {
            (boundary && has_pause(words[i]) && CARDINALS.get(n - 1) == Some(&bare(words[i]).as_str()))
                .then_some(i + 1)?
        }
    };
    let paused = has_pause(word(content - 1));
    if !paused {
        if bare(word(content)) == "is" && bare(word(content + 1)) == "to" {
            content += 2;
        } else if is_bare(word(content), NOT_AFTER)
            || (kind == Kind::Ordinal && is_bare(word(content), NOT_AFTER_ORDINAL))
        {
            return None;
        }
    } else if kind == Kind::Ordinal && n > 1 && !boundary && !word(content - 1).ends_with(',') {
        // "She came second. It was fun."
        return None;
    }
    // "my passport second, the charger": a lost pause, trusted only as one of three.
    Some(Marker { at: i, content, paused: paused && (boundary || n == 1), last })
}

fn find_markers(kind: Kind, words: &[&str]) -> Vec<Marker> {
    let mut markers: Vec<Marker> = Vec::new();
    let mut i = 0;
    while i < words.len() {
        match marker_at(kind, words, i, markers.len() + 1) {
            Some(m) => {
                i = m.content;
                let last = m.last;
                markers.push(m);
                if last {
                    break;
                }
            }
            None => i += 1,
        }
    }
    let enough = match kind {
        Kind::Step | Kind::Number | Kind::Bullet => 2,
        Kind::Ordinal if markers.iter().all(|m| m.paused) => 2,
        Kind::Digit if markers.first().is_some_and(|m| m.at == 0) => 2,
        _ => 3,
    };
    if markers.len() < enough {
        markers.clear();
    }
    markers
}

/// Drop what only connects items: "and then" around it and "go ahead and" in front.
fn trim_item<'a>(mut words: &'a [&'a str]) -> &'a [&'a str] {
    while let Some((last, rest)) = words.split_last() {
        let connects = is_bare(last, &["and", "then", "next", "new", "another"])
            && !ends_with_any(last, &['.', '!', '?']);
        // "open the next" keeps its word; a connector follows a finished item.
        if !connects || (is_bare(last, &["next", "new", "another"]) && !rest.last().is_some_and(|w| has_pause(w) || is_bare(w, &["and", "then"]))) {
            break;
        }
        words = rest;
    }
    loop {
        if words.len() > 1 && is_bare(words[0], &["and", "then"]) {
            words = &words[1..];
        } else if words.len() > 3
            && bare(words[0]) == "go"
            && bare(words[1]) == "ahead"
            && bare(words[2]) == "and"
        {
            words = &words[3..];
        } else {
            return words;
        }
    }
}

fn capitalize(text: &str) -> String {
    let first_word = text.split_whitespace().next().unwrap_or("");
    let mut chars = text.chars();
    match chars.next() {
        // "iPhone" and "eBay" keep their own casing.
        Some(c) if !first_word.chars().skip(1).any(char::is_uppercase) => {
            c.to_uppercase().collect::<String>() + chars.as_str()
        }
        _ => text.to_string(),
    }
}

fn intro_line(text: &str) -> String {
    let mut words: Vec<&str> = text.split_whitespace().collect();
    if words.iter().all(|w| is_bare(w, INTRO_FILLERS)) {
        return String::new();
    }
    if text.ends_with("\n\n") {
        return format!("{}\n\n", text.trim_end());
    }
    let mut end = text.trim_end();
    while words
        .last()
        .is_some_and(|w| is_bare(w, &["and", "then", "so"]) && !ends_with_any(w, &['.', '!', '?']))
    {
        end = end[..end.len() - words.pop().map_or(0, str::len)].trim_end();
    }
    if matches!(
        words.iter().map(|w| bare(w)).collect::<Vec<_>>().join(" ").as_str(),
        "bullet points" | "bullets" | "bullet list" | "bulleted list"
    ) {
        return String::new();
    }
    if end.ends_with(['!', '?']) {
        return format!("{end}\n");
    }
    format!("{}:\n", end.trim_end_matches([',', '.', ';', ':', ' ']))
}

fn render(intro: &str, items: &[Vec<&str>], outro: &str, numbered: bool) -> String {
    let sentences = items
        .iter()
        .any(|item| item[..item.len() - 1].iter().any(|w| ends_sentence(w)))
        || (items.iter().any(|item| item.len() >= 4)
            && items.iter().any(|item| item[item.len() - 1].ends_with('.')));
    let lines: Vec<String> = items
        .iter()
        .enumerate()
        .map(|(n, item)| {
            let joined = item.join(" ");
            let mut line = capitalize(joined.trim_end_matches([',', ';', ':']));
            if line.ends_with('.') && ends_sentence(item[item.len() - 1]) {
                line.pop();
            }
            if sentences && !line.ends_with(['.', '!', '?']) {
                line.push('.');
            }
            if numbered {
                format!("{}. {line}", n + 1)
            } else {
                format!("- {line}")
            }
        })
        .collect();
    let mut out = intro_line(intro) + &lines.join("\n");
    if !outro.trim().is_empty() {
        out.push_str("\n\n");
        out.push_str(outro.trim());
    }
    out
}

/// Byte offset of each word, so text around the list keeps its own line breaks.
fn offsets(text: &str, words: &[&str]) -> Vec<usize> {
    words
        .iter()
        .map(|w| w.as_ptr() as usize - text.as_ptr() as usize)
        .collect()
}

fn marked_list(text: &str) -> Option<String> {
    let words: Vec<&str> = text.split_whitespace().collect();
    let at = offsets(text, &words);
    KINDS.iter().find_map(|&kind| {
        let markers = find_markers(kind, &words);
        let last = markers.last()?;
        // Same word after every ordinal: "first week, second week, third week".
        if kind == Kind::Ordinal && markers.iter().all(|m| !m.paused) {
            let next = |m: &Marker| words.get(m.content).map(|w| bare(w));
            if markers.iter().all(|m| next(m) == next(&markers[0])) {
                return None;
            }
        }
        // The last item stops at a blank line.
        let mut end = words.len();
        for k in last.content + 1..words.len() {
            if text[at[k - 1]..at[k]].contains("\n\n") {
                end = k;
                break;
            }
        }
        let range = |n: usize| {
            let stop = markers.get(n + 1).map_or(end, |m| m.at);
            words.get(markers[n].content..stop).unwrap_or(&[])
        };
        let one_sentence = |item: &[&str]| {
            !trim_item(item).split_last().is_some_and(|(_, rest)| rest.iter().any(|w| ends_sentence(w)))
        };
        // One sentence per item until the last: whatever follows its first sentence is not the list.
        if (0..markers.len() - 1).all(|n| one_sentence(range(n))) {
            if let Some(k) = (last.content..end).find(|&k| ends_sentence(words[k])) {
                end = k + 1;
            }
        }
        let mut items: Vec<Vec<&str>> = Vec::new();
        for n in 0..markers.len() {
            let stop = markers.get(n + 1).map_or(end, |m| m.at);
            let item = trim_item(words.get(markers[n].content..stop)?).to_vec();
            if !item.iter().any(|w| !bare(w).is_empty()) {
                return None;
            }
            items.push(item);
        }
        // "Do step one first and step two later."
        if kind == Kind::Step && items.len() == 2 && items.iter().all(|item| item.len() == 1) {
            return None;
        }
        let outro = at.get(end).map_or("", |&from| &text[from..]);
        Some(render(&text[..at[markers[0].at]], &items, outro, kind != Kind::Bullet))
    })
}

/// First word of an enumeration that was clearly announced: "I need …", "shopping list, …", "…: …".
fn enumeration_start(words: &[&str], i: usize) -> Option<(usize, bool)> {
    let w = bare(words[i]);
    let prev = if i > 0 { bare(words[i - 1]) } else { String::new() };
    let titled = words[i].ends_with([',', '.', ':'])
        && (matches!(w.as_str(), "list" | "following" | "bullets")
            || (w == "points" && prev == "bullet"));
    if titled || words[i].ends_with(':') {
        return Some((i + 1, true));
    }
    let verb = matches!(w.as_str(), "need" | "buy" | "pack") || (w == "up" && prev == "pick");
    (verb && !has_pause(words[i])).then_some((i + 1, false))
}

fn plain_enumeration(text: &str) -> Option<String> {
    let words: Vec<&str> = text.split_whitespace().collect();
    let at = offsets(text, &words);
    (0..words.len()).find_map(|i| {
        let (start, titled) = enumeration_start(&words, i)?;
        let end = (start..words.len())
            .find(|&k| ends_sentence(words[k]))
            .map_or(words.len(), |k| k + 1);
        let mut items: Vec<Vec<&str>> = Vec::new();
        let mut item: Vec<&str> = Vec::new();
        for &word in &words[start..end] {
            item.push(word);
            if word.ends_with(',') {
                items.push(std::mem::take(&mut item));
            }
        }
        if !item.is_empty() {
            items.push(item);
        }
        let mut tail = items.pop()?;
        let mut closed = false;
        if let Some(k) = tail.iter().rposition(|w| is_bare(w, &["and", "or"])) {
            closed = true;
            let after = tail.split_off(k + 1);
            tail.pop();
            if !tail.is_empty() {
                items.push(tail);
            }
            tail = after;
        }
        items.push(tail);
        let ok = items.len() >= 3
            && (closed || titled)
            && items
                .iter()
                .all(|it| (1..=4).contains(&it.len()) && !is_bare(it[0], NOT_ITEM_START));
        if !ok {
            return None;
        }
        let outro = at.get(end).map_or("", |&from| &text[from..]);
        Some(render(&text[..at[start]], &items, outro, false))
    })
}

fn is_numbered(line: &str) -> bool {
    let line = line.trim_start();
    let rest = line.trim_start_matches(|c: char| c.is_ascii_digit());
    rest.len() < line.len() && rest.starts_with(". ")
}

fn already_list(text: &str) -> bool {
    text.lines()
        .filter(|line| {
            let line = line.trim_start();
            is_numbered(line) || line.starts_with("- ") || line.starts_with("• ")
        })
        .count()
        >= 2
}

/// False when the AI split or merged spoken steps, which shifts every number after it.
pub fn keeps_numbering(list: &str, reply: &str) -> bool {
    let count = |text: &str| text.lines().filter(|line| is_numbered(line)).count();
    let spoken = count(list);
    spoken == 0 || spoken == count(reply)
}

pub fn format_lists(text: &str) -> String {
    if already_list(text) {
        return text.to_string();
    }
    marked_list(text)
        .or_else(|| plain_enumeration(text))
        .unwrap_or_else(|| text.to_string())
}

#[cfg(test)]
mod tests {
    use super::super::faithful::local_cleanup;
    use super::{format_lists, keeps_numbering};

    #[test]
    fn shared_golden_cases() {
        let cases: Vec<serde_json::Value> =
            serde_json::from_str(include_str!("../../../shared/dictation/lists_golden.json")).unwrap();
        let mut failed = Vec::new();
        for case in &cases {
            let text = |key: &str| case[key].as_str().unwrap();
            let out = format_lists(text("input"));
            if out != text("output") {
                failed.push(format!("{}\n  got  {out:?}\n  want {:?}", text("name"), text("output")));
            } else if format_lists(&out) != out {
                failed.push(format!("{}: formatting twice changed it", text("name")));
            }
        }
        assert!(failed.is_empty(), "{}", failed.join("\n"));
    }

    #[test]
    fn ai_reply_must_keep_the_spoken_numbers() {
        let list = "1. Open it. Wait.\n2. Close it.";
        assert!(keeps_numbering(list, "1. Open it and wait.\n2. Close it."));
        assert!(!keeps_numbering(list, "1. Open it.\n2. Wait.\n3. Close it."));
        assert!(keeps_numbering("No list here.", "No list here."));
    }

    #[test]
    fn the_whole_cleanup_keeps_the_list_in_every_tone() {
        let raw = "On CurseForge step one, um go ahead and open CurseForge. Open the mod pack. Step two, press on the three dots.";
        for tone in ["default", "casual", "formal"] {
            assert_eq!(
                local_cleanup(raw, tone, true),
                "On CurseForge:\n1. Open CurseForge. Open the mod pack.\n2. Press on the three dots."
            );
        }
    }

    #[test]
    fn spoken_line_breaks_between_items_do_not_matter() {
        assert_eq!(
            local_cleanup("step one open it new line step two close it", "default", true),
            "1. Open it\n2. Close it"
        );
    }
}
