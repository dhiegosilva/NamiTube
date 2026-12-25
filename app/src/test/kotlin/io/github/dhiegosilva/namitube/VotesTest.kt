package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.yt.Resolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VotesTest {
    @Test fun parsesLikesAndDislikes() {
        assertEquals(111053L to 18779L, Resolver.parseVotes("""{"id":"x","likes":111053,"rawDislikes":84,"dislikes":18779,"deleted":false}"""))
    }
    @Test fun rejectsWhatHasNoNumbers() {
        assertNull(Resolver.parseVotes("not json"))
        assertNull(Resolver.parseVotes("""{"likes":5}"""))
        assertNull(Resolver.parseVotes("""{"likes":5,"dislikes":1,"deleted":true}"""))
    }
}
