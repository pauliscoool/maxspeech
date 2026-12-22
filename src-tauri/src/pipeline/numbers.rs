//! Spoken numbers to digits: "in one hour" -> "in 1 hour", "thirty minutes" -> "30 minutes".
//! Mirrored in Android `SpokenNumbers.kt`; keep both and their tests identical.
//! A bare small number ("one of them") and anything before a magnitude word ("one billion")
//! stays as spoken words. Prices get the sign: "fifteen dollars" -> "$15".

const ONES: [&str; 20] = [
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
    "nineteen",
];
const TENS: [&str; 8] = [
    "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
];
const MAGNITUDES: [&str; 6] = [
    "thousand", "million", "billion", "trillion", "thousands", "millions",
];
const UNITS: &[&str] = &[
    "hour", "hours", "hr", "hrs", "minute", "minutes", "min", "mins", "second", "seconds", "sec",
    "secs", "day", "days", "week", "weeks", "month", "months", "year", "years", "percent",
    "dollar", "dollars", "buck", "bucks", "cent", "cents", "euro", "euros", "mile", "miles",
    "km", "kilometer", "kilometers", "meter", "meters", "feet", "inches", "pounds", "kg", "am",
    "pm", "oclock", "degrees",
];
// "one day I'll ..." is a story opener, not a count: only a lead-in like "in" makes it a count.
const SOFT_UNITS: [&str; 8] = ["day", "week", "month", "year", "days", "weeks", "months", "years"];
const COUNT_LEAD: [&str; 8] = ["in", "for", "within", "after", "about", "over", "than", "past"];

fn core(word: &str) -> (&str, &str, &str) {
    let lead_end = word.find(|c: char| c.is_alphanumeric()).unwrap_or(word.len());
    let rest = &word[lead_end..];
    let trail_start = rest
        .char_indices()
        .rev()
        .find(|(_, c)| c.is_alphanumeric())
        .map(|(i, c)| i + c.len_utf8())
        .unwrap_or(0);
    (&word[..lead_end], &rest[..trail_start], &rest[trail_start..])
}

fn ones(p: &str) -> Option<u32> {
    ONES.iter().position(|w| *w == p).map(|i| i as u32)
}

fn tens(p: &str) -> Option<u32> {
    TENS.iter().position(|w| *w == p).map(|i| (i as u32 + 2) * 10)
}

// Ones, or tens with an optional ones: (value, words used).
fn small(parts: &[&str]) -> (u32, usize) {
    let Some(p) = parts.first() else { return (0, 0) };
    if let Some(n) = ones(p) {
        return (n, 1);
    }
    let Some(t) = tens(p) else { return (0, 0) };
    match parts.get(1).and_then(|p| ones(p)) {
        Some(n @ 1..=9) => (t + n, 2),
        _ => (t, 1),
    }
}

fn hundreds(parts: &[&str]) -> Option<u32> {
    let (mut v, mut i) = small(parts);
    if v > 0 && parts.get(i) == Some(&"hundred") {
        let (rest, used) = small(&parts[i + 1..]);
        v = v * 100 + rest;
        i += 1 + used;
    }
    (i == parts.len() && i > 0).then_some(v)
}

fn value(parts: &[&str]) -> Option<u32> {
    let Some(k) = parts.iter().position(|p| *p == "thousand") else { return hundreds(parts) };
    let head = hundreds(&parts[..k]).filter(|v| *v > 0)?;
    let tail = if k + 1 == parts.len() { 0 } else { hundreds(&parts[k + 1..])? };
    Some(head * 1000 + tail)
}

fn parts_of(core: &str) -> Option<Vec<String>> {
    let parts: Vec<String> = core.to_lowercase().split('-').map(str::to_string).collect();
    let ok = parts
        .iter()
        .all(|p| p == "hundred" || p == "thousand" || ones(p).is_some() || tens(p).is_some());
    ok.then_some(parts)
}

fn bare(word: &str) -> String {
    core(word).1.chars().filter(|c| c.is_alphanumeric()).collect::<String>().to_lowercase()
}

// "15" or "1500" as written in a price: "15", "1,500".
fn grouped(number: &str) -> String {
    if number.len() < 4 || !number.chars().all(|c| c.is_ascii_digit()) {
        return number.to_string();
    }
    let mut out = String::new();
    for (i, c) in number.chars().enumerate() {
        if i > 0 && (number.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(c);
    }
    out
}

// A plain number with nothing after it: (lead, digits).
fn amount(word: &str) -> Option<(&str, &str)> {
    let (lead, c, trail) = core(word);
    let ok = trail.is_empty()
        && !lead.contains('$')
        && c.starts_with(|c: char| c.is_ascii_digit())
        && c.chars().all(|c| c.is_ascii_digit() || c == ',' || c == '.');
    ok.then_some((lead, c))
}

/// "15 dollars" -> "$15", "15 dollars and 50 cents" -> "$15.50", "10 to 15 dollars" -> "$10 to $15".
fn prices(words: Vec<String>) -> Vec<String> {
    let mut out: Vec<String> = Vec::with_capacity(words.len());
    let mut i = 0;
    while i < words.len() {
        let unit = words.get(i + 1).map(|w| core(w));
        // Lowercase only: "Dollar Tree" and German "Dollar" are names, not our unit.
        let price = amount(&words[i])
            .zip(unit)
            .filter(|(_, (lead, c, _))| lead.is_empty() && matches!(*c, "dollar" | "dollars"));
        let Some(((lead, number), (_, _, unit_trail))) = price else {
            out.push(words[i].clone());
            i += 1;
            continue;
        };
        let mut text = format!("{lead}${}", grouped(number));
        let mut trail = unit_trail;
        let mut used = 2;
        let at = i + 2 + usize::from(words.get(i + 2).is_some_and(|w| w == "and"));
        if trail.is_empty() && !number.contains('.') {
            if let (Some((l, cents)), Some(w)) = (words.get(at).and_then(|w| amount(w)), words.get(at + 1)) {
                let (_, c, t) = core(w);
                if l.is_empty() && cents.len() <= 2 && matches!(c, "cent" | "cents") {
                    text = format!("{text}.{cents:0>2}");
                    trail = t;
                    used = at + 2 - i;
                }
            }
        }
        // The low end of a range: "10 to 15 dollars", "between 5 and 10 dollars".
        let n = out.len();
        let link = n >= 2
            && (matches!(out[n - 1].as_str(), "to" | "or")
                || (out[n - 1] == "and" && n >= 3 && bare(&out[n - 3]) == "between"));
        if link {
            let (l, c, t) = core(&out[n - 2]);
            let low = amount(&out[n - 2]).map(|(_, c)| c.to_string()).or_else(|| {
                let parts = parts_of(c).filter(|_| t.is_empty())?;
                let refs: Vec<&str> = parts.iter().map(String::as_str).collect();
                value(&refs).map(|v| v.to_string())
            });
            if let Some(low) = low {
                out[n - 2] = format!("{l}${}", grouped(&low));
            }
        }
        out.push(format!("{text}{trail}"));
        i += used;
    }
    out
}

pub fn digits(text: &str) -> String {
    // Line breaks come from spoken formatting and must survive.
    text.split('\n').map(digits_line).collect::<Vec<_>>().join("\n")
}

fn digits_line(text: &str) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    let mut out: Vec<String> = Vec::with_capacity(words.len());
    let mut i = 0;
    while i < words.len() {
        let mut found: Option<(u32, usize)> = None;
        let mut flat: Vec<String> = Vec::new();
        let after = |n: usize| words.get(i + n).map(|w| bare(w)).unwrap_or_default();
        // "a hundred dollars": "a" counts as one, but only in a price.
        let article = bare(words[i]) == "a" && matches!(after(1).as_str(), "hundred" | "thousand");
        for (n, w) in words[i..].iter().take(12).enumerate() {
            let (lead, c, trail) = core(w);
            // "two hundred and fifty"
            if c == "and" && lead.is_empty() && trail.is_empty()
                && flat.last().is_some_and(|p| p == "hundred" || p == "thousand")
            {
                continue;
            }
            // Quotes/brackets or inner punctuation end a number phrase.
            let parts = if n == 0 && article { Some(vec!["one".to_string()]) } else { parts_of(c) };
            let Some(parts) = parts.filter(|_| n == 0 || lead.is_empty()) else { break };
            flat.extend(parts);
            let refs: Vec<&str> = flat.iter().map(String::as_str).collect();
            if let Some(v) = value(&refs) {
                let next = after(n + 1);
                let dollars = matches!(next.as_str(), "dollar" | "dollars");
                // Never cut a number before its "hundred"; thousands become digits only in prices.
                if next != "hundred" && (dollars || (v < 1000 && !article)) {
                    found = Some((v, n + 1));
                }
            }
            if !trail.is_empty() {
                break;
            }
        }
        let Some((v, n)) = found else {
            out.push(words[i].to_string());
            i += 1;
            continue;
        };
        let last = words[i + n - 1];
        let ends_clean = core(last).2.is_empty();
        let next = words.get(i + n).map(|w| bare(w)).unwrap_or_default();
        let prev = out.last().map(|w| bare(w)).unwrap_or_default();
        let counted = ends_clean
            && UNITS.contains(&next.as_str())
            && !(v == 1 && SOFT_UNITS.contains(&next.as_str()) && !COUNT_LEAD.contains(&prev.as_str()));
        let big = ends_clean && MAGNITUDES.contains(&next.as_str());
        if big || !(counted || v >= 21) {
            out.push(words[i].to_string());
            i += 1;
            continue;
        }
        let (lead, _, _) = core(words[i]);
        out.push(format!("{lead}{v}{}", core(last).2));
        i += n;
    }
    prices(out).join(" ")
}

#[cfg(test)]
mod tests {
    use super::digits;

    #[test]
    fn times_become_digits() {
        assert_eq!(digits("let's talk in one hour"), "let's talk in 1 hour");
        assert_eq!(digits("I'll call you in thirty minutes."), "I'll call you in 30 minutes.");
        assert_eq!(digits("it takes two and a half hours"), "it takes two and a half hours");
        assert_eq!(digits("see you in forty-five minutes, ok"), "see you in 45 minutes, ok");
        assert_eq!(digits("One hour later"), "1 hour later");
        assert_eq!(digits("at three pm"), "at 3 pm");
        assert_eq!(digits("it is two hundred fifty dollars"), "it is $250");
        assert_eq!(digits("five percent"), "5 percent");
    }

    #[test]
    fn big_and_loose_numbers_stay_words() {
        assert_eq!(digits("one billion dollars"), "one billion dollars");
        assert_eq!(digits("thirty million people"), "thirty million people");
        assert_eq!(digits("one of them is here"), "one of them is here");
        assert_eq!(digits("I have two cats"), "I have two cats");
        assert_eq!(digits("one, two, three go"), "one, two, three go");
        assert_eq!(digits("one day I will go"), "one day I will go");
        assert_eq!(digits("in one day"), "in 1 day");
        assert_eq!(digits("a hundred times"), "a hundred times");
    }

    #[test]
    fn prices_get_the_sign() {
        assert_eq!(digits("It's fifteen dollars per person, Peter."), "It's $15 per person, Peter.");
        assert_eq!(digits("it's 15 dollars."), "it's $15.");
        assert_eq!(digits("it's $15 each"), "it's $15 each");
        assert_eq!(digits("one dollar"), "$1");
        assert_eq!(digits("fifteen dollars and fifty cents each"), "$15.50 each");
        assert_eq!(digits("two dollars five cents."), "$2.05.");
        assert_eq!(digits("fifty cents"), "50 cents");
        assert_eq!(digits("two hundred and fifty dollars"), "$250");
        assert_eq!(digits("a hundred and fifty dollars"), "$150");
        assert_eq!(digits("fifteen hundred dollars"), "$1,500");
        assert_eq!(digits("one thousand five hundred dollars"), "$1,500");
        assert_eq!(digits("twenty thousand dollars"), "$20,000");
        assert_eq!(digits("ten to fifteen dollars"), "$10 to $15");
        assert_eq!(digits("between five and ten dollars"), "between $5 and $10");
        assert_eq!(digits("one hundred and two hundred dollars"), "100 and $200");
        assert_eq!(digits("five thousand people"), "five thousand people");
        assert_eq!(digits("two million dollars"), "two million dollars");
        assert_eq!(digits("the Dollar Tree"), "the Dollar Tree");
    }

    #[test]
    fn keeps_line_breaks() {
        assert_eq!(digits("in one hour\n\n- thirty minutes"), "in 1 hour\n\n- 30 minutes");
    }

    #[test]
    fn bigger_numbers_become_digits_anywhere() {
        assert_eq!(digits("I have twenty five cats"), "I have 25 cats");
        assert_eq!(digits("we sold ninety nine."), "we sold 99.");
    }
}
