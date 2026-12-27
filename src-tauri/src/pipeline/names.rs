//! Puts a name back where the speech model wrote what it heard: "Superbase" → Supabase,
//! "whisper flow" → WhisperFlow. Names come from the user's dictionary and, if they allow it,
//! from the text around their cursor. The on-device model can't be told about names beforehand.
//! Ordinary words are never touched: one wrong change costs more trust than ten names win.

use std::collections::HashSet;
use std::sync::OnceLock;

use super::vocab::common_words;

const MIN_LETTERS: usize = 3;
/// Names whose sound this long is right are safe to match on sound alone ("cooper netties").
const LONG_SOUND: usize = 5;
const MAX_WORDS: usize = 3;

struct Name<'a> {
    text: &'a str,
    letters: String,
    sound: String,
    words: usize,
    /// Also an ordinary word or a well-known name ("Sarah"): heard words must look like a name too.
    known: bool,
}

#[derive(Clone, Copy)]
struct Word {
    start: usize,
    end: usize,
    /// End without a possessive "'s".
    stem_end: usize,
    starts_sentence: bool,
}

fn known(word: &str) -> bool {
    static WORDS: OnceLock<HashSet<&'static str>> = OnceLock::new();
    WORDS
        .get_or_init(|| crate::autocorrect::FREQ_EN.lines().filter_map(|l| l.split_whitespace().next()).collect())
        .contains(word)
}

fn everyday(word: &str) -> bool {
    static WORDS: OnceLock<HashSet<String>> = OnceLock::new();
    WORDS.get_or_init(common_words).contains(word)
}

fn letters(text: &str) -> String {
    text.chars().filter(|c| c.is_alphanumeric()).flat_map(char::to_lowercase).collect()
}

/// What a word sounds like, roughly: its consonants, with the pairs speech models mix up
/// (b/p, d/t, g/k, v/f, z/s) as one, and without an "r" that many people don't pronounce.
fn sound(letters: &str) -> String {
    let c: Vec<char> = letters.chars().collect();
    let at = |i: usize| c.get(i).copied().unwrap_or(' ');
    let vowel = |ch: char| "aeiouy".contains(ch);
    let mut out = String::new();
    let mut i = 0;
    while i < c.len() {
        let (ch, next) = (c[i], at(i + 1));
        let first = i == 0;
        let (code, used) = match (ch, next) {
            ('p', 'h') => ("f", 2),
            ('c' | 's', 'h') => ("x", 2),
            ('t', 'h') => ("t", 2),
            ('c', 'k') => ("k", 2),
            ('g', 'h') => (if first { "k" } else { "" }, 2),
            ('k', 'n') if first => ("n", 2),
            ('w', 'r') if first => ("r", 2),
            ('w', 'h') => ("w", 2),
            ('c', 'e' | 'i' | 'y') => ("s", 1),
            ('g', 'e' | 'i' | 'y') => ("x", 1),
            ('r', n) if !first && vowel(c[i - 1]) && !vowel(n) => ("", 1),
            ('c' | 'q' | 'g' | 'k', _) => ("k", 1),
            ('j', _) => ("x", 1),
            ('x', _) => ("ks", 1),
            ('z' | 's', _) => ("s", 1),
            ('v' | 'f', _) => ("f", 1),
            ('d' | 't', _) => ("t", 1),
            ('b' | 'p', _) => ("p", 1),
            ('w' | 'h', _) if !first => ("", 1),
            (v, _) if vowel(v) => (if first { "a" } else { "" }, 1),
            _ => ("", 0),
        };
        if used == 0 {
            // l, m, n, r, digits and letters outside a-z stand for themselves.
            out.push(ch);
        } else if !(i > 0 && c[i - 1] == ch && out.ends_with(code)) {
            out.push_str(code);
        }
        i += used.max(1);
        while used == 0 && at(i) == ch {
            i += 1;
        }
    }
    out
}

fn distance(a: &str, b: &str) -> usize {
    let b: Vec<char> = b.chars().collect();
    let mut row: Vec<usize> = (0..=b.len()).collect();
    for (i, ca) in a.chars().enumerate() {
        let mut diagonal = row[0];
        row[0] = i + 1;
        for (j, &cb) in b.iter().enumerate() {
            let above = row[j + 1];
            row[j + 1] = (above + 1).min(row[j] + 1).min(diagonal + usize::from(ca != cb));
            diagonal = above;
        }
    }
    row[b.len()]
}

fn words_of(text: &str) -> Vec<Word> {
    let mut out: Vec<Word> = Vec::new();
    let mut start = None;
    let mut last_end = 0;
    for (i, c) in text.char_indices().chain([(text.len(), ' ')]) {
        match (c.is_alphanumeric() || (matches!(c, '\'' | '’') && start.is_some()), start) {
            (true, None) => start = Some(i),
            (false, Some(s)) => {
                let word = text[s..i].trim_end_matches(['\'', '’']);
                let stem = word.strip_suffix("'s").or_else(|| word.strip_suffix("’s")).unwrap_or(word);
                let starts_sentence = out.is_empty() || text[last_end..s].contains(['.', '!', '?', '\n', ':']);
                out.push(Word { start: s, end: s + word.len(), stem_end: s + stem.len(), starts_sentence });
                last_end = s + word.len();
                start = None;
            }
            _ => {}
        }
    }
    out
}

fn capitalized(word: &str) -> bool {
    word.chars().next().is_some_and(char::is_uppercase)
}

pub fn fix_names(text: &str, names: &[String]) -> String {
    let names: Vec<Name> = names
        .iter()
        .map(|n| n.trim())
        .filter_map(|n| {
            let l = letters(n);
            let parts: Vec<String> = n.split_whitespace().map(letters).filter(|p| !p.is_empty()).collect();
            let acronym = l.len() < 5 && !n.chars().any(char::is_lowercase);
            (l.chars().count() >= MIN_LETTERS && !acronym && !parts.iter().all(|p| everyday(p))).then(|| Name {
                text: n,
                sound: sound(&l),
                letters: l,
                words: parts.len(),
                known: parts.iter().all(|p| known(p)),
            })
        })
        .collect();
    let words = words_of(text);
    let mut out = String::with_capacity(text.len());
    let (mut copied, mut i) = (0, 0);
    'words: while i < words.len() {
        for count in (1..=MAX_WORDS.min(words.len() - i)).rev() {
            let window = &words[i..i + count];
            let joined = window.windows(2).all(|w| {
                w[0].stem_end == w[0].end && matches!(&text[w[0].end..w[1].start], " " | "-")
            });
            if !joined {
                continue;
            }
            if let Some(name) = find_name(text, window, &names) {
                let last = window[count - 1];
                out.push_str(&text[copied..window[0].start]);
                out.push_str(name.text);
                copied = last.stem_end;
                i += count;
                continue 'words;
            }
        }
        i += 1;
    }
    out.push_str(&text[copied..]);
    out
}

fn find_name<'a>(text: &str, heard: &[Word], names: &'a [Name]) -> Option<&'a Name<'a>> {
    let parts: Vec<&str> = heard.iter().map(|w| &text[w.start..w.stem_end]).collect();
    let l = letters(&parts.concat());
    let unknown = parts.iter().any(|p| !known(&p.to_lowercase()));
    // Right letters, wrong form: "whisper flow", "github". An ordinary word stays one.
    let same = names.iter().find(|n| n.letters == l);
    if same.is_some() {
        return same.filter(|n| unknown || (heard.len() > 1 && (!n.known || heard.len() == n.words)));
    }
    let heard_sound = sound(&l);
    let like_a_name = parts.iter().zip(heard).all(|(p, w)| {
        capitalized(p) && !w.starts_sentence && !everyday(&p.to_lowercase())
    });
    names.iter().find(|name| {
        if heard.len() > name.words + 1 || heard_sound != name.sound {
            return false;
        }
        let len = name.letters.chars().count();
        // "Graphana" is Grafana in another spelling, not two letters off.
        let far = distance(&l.replace("ph", "f"), &name.letters.replace("ph", "f"));
        if name.known {
            return heard.len() == name.words && far == 1 && like_a_name;
        }
        if unknown || like_a_name {
            let long = name.sound.chars().count() >= LONG_SOUND;
            return far <= if long { len.max(l.chars().count()) / 2 } else { (len / 4).max(1) };
        }
        // Two ordinary words that together sound like one long name ("super base").
        heard.len() == 2 && name.words == 1 && len >= 8 && far <= 2
    })
}

const MAX_NAMES: usize = 60;

/// Names in a text from the screen, nearest first (the text starts at the cursor's field).
/// Ordinary words only count where a sentence writes them like a name ("thanks to Sarah").
pub fn names_in(text: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for line in text.lines() {
        let words = words_of(line);
        for (i, w) in words.iter().enumerate() {
            let word = &line[w.start..w.stem_end];
            let lower = word.to_lowercase();
            let mut inner = word.chars().skip(1);
            let plain = inner.all(char::is_lowercase);
            let name = capitalized(word)
                && word.chars().count() >= MIN_LETTERS
                && word.chars().all(char::is_alphabetic)
                && !everyday(&lower)
                && if known(&lower) {
                    let before = i.checked_sub(1).map(|p| line[words[p].start..words[p].end].to_lowercase());
                    plain && !w.starts_sentence && before.is_some_and(|b| everyday(&b))
                } else {
                    // "OpenFile" is code, not a name.
                    word.chars().any(char::is_lowercase) && (plain || !parts_known(word))
                };
            if name && !out.iter().any(|n| n == word) {
                out.push(word.to_string());
                if out.len() == MAX_NAMES {
                    return out;
                }
            }
        }
    }
    out
}

/// Every part of a "PascalCase" word is an ordinary word.
fn parts_known(word: &str) -> bool {
    let mut parts: Vec<String> = Vec::new();
    for c in word.chars() {
        if c.is_uppercase() || parts.is_empty() {
            parts.push(String::new());
        }
        parts.last_mut().expect("just pushed").extend(c.to_lowercase());
    }
    parts.iter().all(|p| known(p))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_come_from_the_text_around_the_cursor() {
        let email = "Thanks to Siobhan and Sara for the Grafana board.\nSend Message\nSettings\nThe weather is nice. Nobody called OpenFile or useState.\nHi Dmitri, the USB drive";
        assert_eq!(names_in(email), ["Siobhan", "Sara", "Grafana", "Dmitri"]);
        let seen = names_in(email);
        assert_eq!(fix_names("Tell Shivon and Sarah, please.", &seen), "Tell Shivon and Sara, please.");
        assert_eq!(fix_names("open the graphana board and open file", &seen), "open the Grafana board and open file");
        assert!(names_in("").is_empty());
    }

    fn dict(words: &[&str]) -> Vec<String> {
        words.iter().map(|w| w.to_string()).collect()
    }

    /// Names people save: products, people, places.
    fn saved() -> Vec<String> {
        dict(&[
            "Supabase", "Vercel", "WhisperFlow", "OpenCloud", "Instagram", "Kubernetes", "Tailscale", "CurseForge",
            "Figma", "HubSpot", "PostgreSQL", "TypeScript", "Coolify", "Codemagic", "Anthropic", "Deepgram",
            "Sarah", "Jon", "Anya", "Dimitri", "Siobhan", "Kaitlyn", "Mikhail", "Priya", "Nguyen", "Sarah Connor",
            "Reykjavik", "Shopify", "Zapier", "Notion", "Obsidian", "Grafana", "Terraform", "Lovable", "Eastern",
            "Europe", "AI", "UI", "MD", "VPS",
        ])
    }

    #[test]
    fn misheard_names_come_back() {
        let d = saved();
        for (heard, want) in [
            ("Put it in Superbase, please.", "Put it in Supabase, please."),
            ("the super base table", "the Supabase table"),
            ("deploy it to Versel now", "deploy it to Vercel now"),
            ("Versel's logs", "Vercel's logs"),
            ("I use whisper flow a lot", "I use WhisperFlow a lot"),
            ("on open cloud", "on OpenCloud"),
            ("a cooper netties cluster", "a Kubernetes cluster"),
            ("the tail scale network", "the Tailscale network"),
            ("ask Sara about it", "ask Sarah about it"),
            ("Hi John, thanks", "Hi Jon, thanks"),
            ("call Dmitri back", "call Dimitri back"),
            ("tell Sara Conner today", "tell Sarah Connor today"),
        ] {
            assert_eq!(fix_names(heard, &d), want);
        }
    }

    #[test]
    fn ordinary_speech_stays_as_it_is() {
        let d = saved();
        for text in [
            "The vessel is for sale in the harbor.",
            "She got a sari and a sorry note.",
            "Vessel traffic is up. Marcel and Purcell agree.",
            "an open window, a cloud, a super nice base",
            "I love able people from the East and Easton.",
            "It's John's notion of an open cloud-free sky.",
            "",
        ] {
            // The two that are names: spelled letter for letter, and heard as a person's name.
            let same = text.replace("open cloud", "OpenCloud").replace("John's", "Jon's");
            assert_eq!(fix_names(text, &d), same);
        }
        assert_eq!(fix_names("Superbase", &[]), "Superbase");
    }

    /// Every bundled English word and the most common word pairs: none may turn into a name, except
    /// pairs that spell it letter for letter. Every tenth pair; all 240,000 with NAMES_ALL_PAIRS=1.
    #[test]
    fn no_common_word_or_pair_turns_into_a_name() {
        let d = saved();
        let singles = crate::autocorrect::FREQ_EN.lines().filter_map(|l| l.split_whitespace().next());
        let step = if std::env::var_os("NAMES_ALL_PAIRS").is_some() { 1 } else { 10 };
        let pairs = crate::autocorrect::BIGRAM_EN.lines().step_by(step).filter_map(|l| l.rsplit_once(' ').map(|p| p.0));
        // One text, one word or pair per line, so the names are prepared once.
        let text = singles.chain(pairs).collect::<Vec<_>>().join("\n");
        let fixed = fix_names(&text, &d);
        let wrong: Vec<_> = text
            .lines()
            .zip(fixed.lines())
            .filter(|(a, b)| a != b && letters(a) != letters(b))
            .collect();
        assert!(wrong.is_empty(), "{} changed: {:?}", wrong.len(), &wrong[..wrong.len().min(40)]);
    }
}
