package moe.antimony.hoshi.shiori

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import moe.antimony.hoshi.features.comic.ComicOfflineOcrEngine
import moe.antimony.hoshi.features.comic.ComicVisionOcrEngine
import moe.antimony.hoshi.features.comic.MlKitJapaneseOcrEngine
import moe.antimony.hoshi.features.comic.VisionLlmOcrClient
import moe.antimony.hoshi.features.translation.LlmSentenceTranslator
import moe.antimony.hoshi.features.translation.MlKitOfflineSentenceTranslator
import moe.antimony.hoshi.features.translation.OfflineSentenceTranslator
import moe.antimony.hoshi.features.translation.OpenAiCompatibleLlmTranslator

/** Shiori-only bindings, kept out of upstream's HoshiBindingsModule so merges never touch them. */
@Module
@InstallIn(SingletonComponent::class)
internal interface ShioriBindingsModule {
    @Binds
    @Singleton
    fun bindOfflineSentenceTranslator(translator: MlKitOfflineSentenceTranslator): OfflineSentenceTranslator

    @Binds
    @Singleton
    fun bindLlmSentenceTranslator(translator: OpenAiCompatibleLlmTranslator): LlmSentenceTranslator

    @Binds
    @Singleton
    fun bindComicOfflineOcrEngine(engine: MlKitJapaneseOcrEngine): ComicOfflineOcrEngine

    @Binds
    @Singleton
    fun bindComicVisionOcrEngine(engine: VisionLlmOcrClient): ComicVisionOcrEngine
}
