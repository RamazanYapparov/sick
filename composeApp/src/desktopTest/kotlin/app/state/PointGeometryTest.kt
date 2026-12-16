package app.state

import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.ImagePoint
import java.nio.file.Path
import kotlin.test.*

class PointGeometryTest {
    private val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("map.png")))
    private val target = Answer.Point(image, 0.5, 0.5, aspectRatio = 8.0, deviation = 0.1)

    @Test fun `actual dimensions determine the circle including its boundary`() {
        for ((w, h) in listOf(800 to 400, 400 to 800, 400 to 400)) {
            val geometry = PointGeometry(w.toDouble(), h.toDouble())
            assertEquals(40.0, geometry.radius(target))
            assertEquals(true, geometry.hit(target, ImagePoint(0.5 + 40.0 / w, 0.5)))
            assertEquals(true, geometry.hit(target, ImagePoint(0.5, 0.5 - 40.0 / h)))
            assertEquals(true, geometry.hit(target, ImagePoint(0.5 + 24.0 / w, 0.5 + 32.0 / h)))
            assertEquals(false, geometry.hit(target, ImagePoint(0.5 + 24.0 / w, 0.5 + 32.01 / h)))
            assertNull(geometry.hit(target.copy(deviation = 0.0), ImagePoint(0.5, 0.5)))
        }
    }
}
