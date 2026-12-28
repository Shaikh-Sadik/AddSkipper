package com.focusguard.app.alarm

import kotlin.random.Random

/**
 * Curated, natural English paragraphs for voice-to-dismiss alarms.
 * Avoids awkward symbols or digits so SpeechRecognizer matches reliably across accents.
 */
object ParagraphBank {

    private val shortParagraphs = listOf(
        "Morning light enters through the window and marks a clean start. I will stand up right now, drink a glass of water, and begin the day with focus.",
        "Discipline is choosing what matters most over what feels easiest in the moment. Today is a fresh opportunity to keep my promises to myself.",
        "Small daily actions build strong habits over time. Getting out of bed on the first alarm gives me calm control over my morning routine.",
        "The quiet hours before the world wakes up are the best time to think clearly. I am awake, ready, and moving forward with purpose.",
        "Every big goal begins with one honest step taken without delay. I leave my bed behind and greet this new morning with steady energy.",
        "Focus grows when distractions stay out of reach. I will protect my attention today, finish my top task first, and stay proud of my effort.",
        "Fresh air and a stretch will wake my body faster than five extra minutes of sleep. I am already awake and choosing a better morning.",
        "Patience and consistency outlast sudden bursts of excitement. Show up today, do the simple work well, and let progress compound naturally.",
        "A clear desk and a calm mind make hard problems much easier to solve. Let me start strong by taking one deep breath and sitting upright.",
        "Promises kept to myself build lasting confidence. I set this alarm for a reason, and right now I honor that decision fully.",
        "Good mornings rarely happen by accident. They are created by waking on time, moving quickly, and keeping the first hour simple and bright.",
        "Progress does not require perfection today. It only requires waking up, beginning honestly, and refusing to drift back under the blanket."
    )

    private val mediumParagraphs = listOf(
        "The difference between a rushed morning and a calm one is usually just fifteen minutes of honest effort. When I rise on time instead of hitting snooze, I give myself space to wash up, breathe deeply, and step into the day without stress or hurry.",
        "Strong habits are shaped in ordinary moments like this one. Reading these words out loud wakes my brain, clears away sleepiness, and reminds me that my goals are far more valuable than a few restless minutes of extra dreaming.",
        "Outside, the morning air is cooler and the streets are still mostly quiet. This peaceful stretch of time belongs entirely to me. If I use the first hour thoughtfully, the rest of the day flows with much greater clarity and confidence.",
        "No app, reminder, or schedule can replace the simple decision to stand up right now. Comfort whispers that later is fine, yet real satisfaction always arrives when I choose action early and follow through without making excuses.",
        "Learning to manage attention is one of the rarest skills in modern life. By keeping my mind sharp and my mornings steady, I protect both my energy and my time for the people, projects, and health that genuinely matter.",
        "When yesterday felt unfinished or tiring, today offers a clean sheet of paper. I do not need to fix everything in a single morning. I only need to open my eyes, stand beside the bed, and complete the very first helpful habit.",
        "Great builders, athletes, and writers all share a quiet respect for routine. They do not wait for ideal moods before starting work. They wake up, put their feet firmly on the floor, and trust steady repetition to carry them forward.",
        "Drinking cold water, opening the curtains, and moving my shoulders for one minute will tell my body that night is officially over. Once my energy rises, I will be glad I read this paragraph instead of hiding beneath the pillow.",
        "Time moves at the exact same speed whether I spend it drifting or building something meaningful. Choosing to rise right now turns the first hour from a regret into an advantage that stays with me until evening.",
        "Every challenge shrinks once I face it fully awake. Fear and laziness thrive in half sleep, while clarity returns the second I sit up, speak plainly, and take ownership of the hours waiting ahead of me today.",
        "Consistency beats intensity almost every single week. A modest morning routine repeated with care for thirty straight days creates deeper change than a frantic burst of motivation that disappears after a single weekend.",
        "I am awake, my mind is turning on, and I am grateful for another day to learn and improve. Let me finish reading calmly, step onto the floor right away, and give my best effort to what sits in front of me."
    )

    private val longParagraphs = listOf(
        "Mornings test whether our plans belong to our strongest self or our sleepiest self. When the alarm rings in the dark, every excuse suddenly sounds reasonable and every bed feels twice as warm. Yet reading these sentences clearly proves that I am already conscious enough to choose better. If I rise right now, splash cool water on my face, and begin my routine without delay, I earn a small victory before anyone else has even checked the clock. That single victory sets the tone for every decision that follows today.",
        "Most lasting improvements in life look surprisingly quiet from the outside. They rarely involve dramatic speeches or sudden luck. Instead, they grow from ordinary mornings where a person decides to keep their word, protect their focus, and take care of their body and mind. Skipping cheap distractions and waking on schedule may seem minor in isolation, yet across weeks and months these steady habits reshape confidence, energy, and peace of mind. I choose to start that quiet streak again right here and right now.",
        "A calm, productive afternoon is almost always bought during the first hour after waking. When I rush out of bed late, my mind spends half the day playing catch up and reacting to whatever pops onto the screen. When I wake on time, breathe slowly, drink a full glass of water, and look at my priorities clearly, I move through the day instead of being dragged by it. Finishing this paragraph out loud is my first intentional step toward a focused, steady, and rewarding day ahead.",
        "Imagine reaching the end of tonight feeling genuinely proud of how I spent the hours between sunrise and sleep. That feeling does not come from wishing harder or downloading another checklist. It comes from handling the small hinge moments properly, starting with getting up when the alarm asks me to move. Speak every word clearly, stretch both arms high above my head once this alarm stops, and leave the bedroom right away so momentum stays safely on my side.",
        "Real freedom grows out of self control rather than doing whatever impulse asks in the moment. Whether it is turning away from mindless scrolling, choosing healthy food, or rising straight out of bed on time, each small restraint strengthens my ability to direct my own life. Sleepiness will fade in less than three minutes once I start walking around the room. My future self will thank me tonight for standing up decisively this very morning instead of bargaining for more sleep.",
        "Notice how much lighter the room feels once I stop fighting the alarm and simply wake up. Reading aloud shifts my mind from passive fog into active awareness. After this sound fades, I will keep my momentum simple: sit up, stand straight, make the bed, drink water, and spend the next ten minutes away from random feeds. One clean morning does not guarantee a perfect week, yet it always makes tomorrow noticeably easier and keeps my focus firmly intact.",
        "The world is full of clever noise competing for every spare second of human attention. Building a life I respect means learning to pause, think clearly, and choose where my eyes and hours go. That discipline begins before breakfast, in the quiet honesty of refusing to lose the first battle of the day to a pillow. Every clear word I speak right now sharpens my voice, steadies my breathing, and opens the door to a focused, calm, and purposeful morning.",
        "When energy feels low, action usually creates motivation instead of waiting for motivation to arrive. Sitting upright, speaking a full paragraph out loud, and stepping into brighter light gives my body unmistakable signals that the day has begun. I do not have to solve every difficult task before lunch. I only need to protect my morning clarity, knock out the most important job steadily, and treat my time with the respect it genuinely deserves.",
        "Think about the habits I want to carry six months from today. They will not magically appear on a future Monday morning unless I practice a small piece of them right now. Waking reliably, staying calm under pressure, and finishing what I start are skills built one repetition at a time. Reading these lines cleanly is today's repetition. Let me finish strong, put the phone down on the desk, and walk directly toward the start of a great day.",
        "Good sleep restores the body, while a strong wake up launches the mind. Lying half asleep after the alarm rings rarely gives real rest; it only leaves me groggy and frustrated with myself. Rising right away feels awkward for roughly sixty seconds and wonderful for the next sixteen hours. I accept those sixty seconds gladly, speak clearly until the lock releases, and carry that simple honesty into every hour waiting on my calendar today.",
        "Every person who builds something worthwhile learns to handle mornings without drama. There is no need to feel wildly excited when the room is still cool and quiet. Simply open the curtains, take a deep breath, move slowly through the first basic steps, and trust that alertness always follows movement. Reading aloud proves I am here, present, and ready to trade comfort for steady progress. Let me cross the finish line of this paragraph and begin properly.",
        "Calm determination is stronger than loud enthusiasm because it still works when the morning feels ordinary or tiring. Right now I am fully awake, breathing steadily, and choosing to lead my day instead of drifting through it. Once the alarm stops ringing, I will not lie back down even for one minute. I will rise immediately, drink cool water, and take care of the essentials first so tonight ends with clarity, gratitude, and quiet pride."
    )

    fun pickRandom(difficulty: ParagraphDifficulty, random: Random = Random.Default): String {
        val list = when (difficulty) {
            ParagraphDifficulty.SHORT -> shortParagraphs
            ParagraphDifficulty.MEDIUM -> mediumParagraphs
            ParagraphDifficulty.LONG -> longParagraphs
        }
        return list[random.nextInt(list.size)]
    }
}
