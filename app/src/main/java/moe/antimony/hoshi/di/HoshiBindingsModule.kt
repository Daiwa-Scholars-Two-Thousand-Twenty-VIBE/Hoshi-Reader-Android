package moe.antimony.hoshi.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import moe.antimony.hoshi.features.bookshelf.AndroidBookshelfRepository
import moe.antimony.hoshi.features.bookshelf.BookshelfRepository
import moe.antimony.hoshi.features.comic.ComicOfflineOcrEngine
import moe.antimony.hoshi.features.comic.ComicVisionOcrEngine
import moe.antimony.hoshi.features.comic.MlKitJapaneseOcrEngine
import moe.antimony.hoshi.features.comic.VisionLlmOcrClient
import moe.antimony.hoshi.features.dictionary.AndroidDictionarySearchRepository
import moe.antimony.hoshi.features.dictionary.AndroidDictionaryViewModelRepository
import moe.antimony.hoshi.features.dictionary.DictionarySearchRepository
import moe.antimony.hoshi.features.dictionary.DictionaryViewModelRepository
import moe.antimony.hoshi.features.reader.HttpReaderFontRemoteDataSource
import moe.antimony.hoshi.features.reader.ReaderFontRemoteDataSource
import moe.antimony.hoshi.features.statistics.AndroidStatisticsRepository
import moe.antimony.hoshi.features.statistics.StatisticsDateProvider
import moe.antimony.hoshi.features.statistics.StatisticsRepository
import moe.antimony.hoshi.features.statistics.SystemStatisticsDateProvider
import moe.antimony.hoshi.features.sync.DeviceCodeDriveAuthorizer
import moe.antimony.hoshi.features.sync.DriveAccessTokenProvider
import moe.antimony.hoshi.features.sync.DriveAuthorizer
import moe.antimony.hoshi.features.sync.DriveSyncDataSource
import moe.antimony.hoshi.features.sync.TtuDriveHandler
import moe.antimony.hoshi.features.sync.GoogleDriveAuth
import moe.antimony.hoshi.features.translation.LlmSentenceTranslator
import moe.antimony.hoshi.features.translation.MlKitOfflineSentenceTranslator
import moe.antimony.hoshi.features.translation.OfflineSentenceTranslator
import moe.antimony.hoshi.features.translation.OpenAiCompatibleLlmTranslator
import moe.antimony.hoshi.features.update.AndroidUpdateDownloadManager
import moe.antimony.hoshi.features.update.GitHubReleaseUpdateRepository
import moe.antimony.hoshi.features.update.ReleaseUpdateRepository
import moe.antimony.hoshi.features.update.UpdateDownloadController

@Module
@InstallIn(SingletonComponent::class)
internal interface HoshiBindingsModule {
    @Binds
    @Singleton
    fun bindReaderFontRemoteDataSource(dataSource: HttpReaderFontRemoteDataSource): ReaderFontRemoteDataSource

    @Binds
    @Singleton
    fun bindDriveAuthorizer(authorizer: GoogleDriveAuth): DriveAuthorizer

    @Binds
    @Singleton
    fun bindDriveAccessTokenProvider(authorizer: GoogleDriveAuth): DriveAccessTokenProvider

    @Binds
    @Singleton
    fun bindDriveSyncDataSource(client: TtuDriveHandler): DriveSyncDataSource

    @Binds
    @Singleton
    fun bindBookshelfRepository(repository: AndroidBookshelfRepository): BookshelfRepository

    @Binds
    @Singleton
    fun bindDictionaryViewModelRepository(repository: AndroidDictionaryViewModelRepository): DictionaryViewModelRepository

    @Binds
    @Singleton
    fun bindDictionarySearchRepository(repository: AndroidDictionarySearchRepository): DictionarySearchRepository

    @Binds
    @Singleton
    fun bindStatisticsRepository(repository: AndroidStatisticsRepository): StatisticsRepository

    @Binds
    fun bindStatisticsDateProvider(provider: SystemStatisticsDateProvider): StatisticsDateProvider

    @Binds
    @Singleton
    fun bindUpdateDownloadController(manager: AndroidUpdateDownloadManager): UpdateDownloadController

    @Binds
    @Singleton
    fun bindReleaseUpdateRepository(repository: GitHubReleaseUpdateRepository): ReleaseUpdateRepository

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
