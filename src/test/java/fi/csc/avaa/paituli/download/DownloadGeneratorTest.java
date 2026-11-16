package fi.csc.avaa.paituli.download;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.microprofile.context.ManagedExecutor;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import fi.csc.avaa.paituli.LogCapture;
import fi.csc.avaa.paituli.LogCapture.Line;
import fi.csc.avaa.paituli.constants.DownloadType;
import fi.csc.avaa.paituli.download.io.FileOperationException;
import fi.csc.avaa.paituli.download.io.FileOperations;
import fi.csc.avaa.paituli.download.io.FileSizeOperations;
import fi.csc.avaa.paituli.download.io.FileSizesException;
import fi.csc.avaa.paituli.model.DownloadJob;
import fi.csc.avaa.paituli.model.DownloadRequest;
import fi.csc.avaa.paituli.service.LogService;
import io.quarkus.runtime.StartupEvent;

@ExtendWith(MockitoExtension.class)
public class DownloadGeneratorTest {

    @Mock
    private FileOperations fileOperations;

    @Mock
    private LogService logService;

    @Mock
    private ManagedExecutor managedExecutor;

    @Spy
    @InjectMocks
    private DownloadGenerator generator;

    @Captor
    ArgumentCaptor<List<String>> listCaptor;

    @Captor
    ArgumentCaptor<String> stringCaptor;

    private final String inputPath = "/foo/";
    private final String outputPath = "/bar";
    private final String ftpBaseUrl = "http://ftp.example.com";
    private final String filePrefix = "batman_";

    @BeforeEach
    public void init() {
        generator.inputPath = inputPath;
        generator.ftpBaseUrl = ftpBaseUrl;
    }

    @Test
    public void startupShouldLogTheConfig() {
        try (LogCapture log = LogCapture.of(DownloadGenerator.class)) {
            generator.onStart(new StartupEvent());

            assertThat(log.lines())
                    .extracting(Line::message)
                    .containsExactly("Reading files from /foo/, URL lists pointing to http://ftp.example.com");
        }
    }

    // Shorthand method
    DownloadJob processDummyJob(DownloadRequest request) {
        DownloadJob job = new DownloadJob(request, filePrefix, outputPath);
        generator.processJob(job);
        return job;
    }

    @Test
    public void fileShouldBePackagedToOutputFile() {
        final String filePath = "file.zip";
        final List<String> filePaths = Collections.singletonList(filePath);
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = filePaths;

        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath)))
                .thenReturn(true);

        DownloadJob job = processDummyJob(request);

        assertThat(job.outputFilename)
                .startsWith(filePrefix)
                .endsWith(DownloadType.ZIP.getExtension());

        Mockito.verify(fileOperations)
                .fileExists(absolutePathFor(filePath));

        Mockito.verify(fileOperations)
                .zipper(eq(job), listCaptor.capture());

        assertThat(listCaptor.getValue())
                .hasSize(1)
                .contains(absolutePathFor(filePath));
        assertThat(job.outputFilePath)
                .startsWith(outputPath + "/" + filePrefix)
                .endsWith(DownloadType.ZIP.getExtension());
    }

    @Test
    public void jobCancelledDuringSizeCheckShouldNotBeZipped() {
        final String filePath = "file.zip";
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = Collections.singletonList(filePath);

        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath)))
                .thenReturn(true);

        DownloadJob job = new DownloadJob(request, filePrefix, outputPath);
        generator.fileSizeOperations = new FileSizeOperations() {
            @Override
            public long count(List<String> absolutePaths) {
                job.cancelled = true;
                return 0;
            }
        };
        generator.processJob(job);

        Mockito.verify(fileOperations, Mockito.never()).zipper(any(), anyList());
    }

    @Test
    public void fileFtpUrlShouldBeWrittenToOutput() {
        final String filePath = "file.zip";
        final List<String> filePaths = Collections.singletonList(filePath);
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.LIST;
        request.filePaths = filePaths;

        String absolutePath = absolutePathFor(filePath);
        String ftpUrl = ftpUrlFor(absolutePath);

        Mockito.when(fileOperations.fileExists(absolutePath))
                .thenReturn(true);
        filesStandForThemselves();

        DownloadJob job = processDummyJob(request);

        assertThat(job.outputFilename)
                .startsWith(filePrefix)
                .endsWith(DownloadType.LIST.getExtension());

        Mockito.verify(fileOperations)
                .fileExists(absolutePath);
        Mockito.verify(fileOperations)
                .writeUrlList(listCaptor.capture(), stringCaptor.capture());

        assertThat(listCaptor.getValue())
                .hasSize(1)
                .contains(ftpUrl);
        assertThat(stringCaptor.getValue())
                .startsWith(outputPath + "/" + filePrefix)
                .endsWith(DownloadType.LIST.getExtension());
    }

    @Test
    public void ftpUrlsShouldBeSortedAlphabetically() {
        final String filePathD = "d.zip";
        final String filePathA = "a.zip";
        final String wildcardFilePath = "*.zip";
        final List<String> filePaths = Arrays.asList(filePathD, filePathA, wildcardFilePath);
        final String wildcardFilePathAsRegex = ".*\\.zip";
        final String filePathC = "c.zip";
        final String filePathB = "b.zip";
        final List<String> matchingFiles = Arrays.asList(
                absolutePathFor(filePathC),
                absolutePathFor(filePathB)
        );
        final int lastSeparatorIndex = inputPath.lastIndexOf('/');
        final String basePath = inputPath.substring(0, lastSeparatorIndex);

        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.LIST;
        request.filePaths = filePaths;


        Mockito.when(fileOperations.fileExists(absolutePathFor(filePathD)))
                .thenReturn(true);
        Mockito.when(fileOperations.fileExists(absolutePathFor(filePathA)))
                .thenReturn(true);
        Mockito.when(fileOperations.findFilenamesMatchingRegex(basePath, wildcardFilePathAsRegex))
                .thenReturn(matchingFiles);
        filesStandForThemselves();

        DownloadJob job = processDummyJob(request);

        assertThat(job.outputFilename)
                .startsWith(filePrefix)
                .endsWith(DownloadType.LIST.getExtension());

        Mockito.verify(fileOperations)
                .fileExists(absolutePathFor(filePathD));
        Mockito.verify(fileOperations)
                .fileExists(absolutePathFor(filePathA));
        Mockito.verify(fileOperations)
                .writeUrlList(listCaptor.capture(), stringCaptor.capture());

        assertThat(listCaptor.getValue())
                .hasSize(4)
                .containsExactly(
                        ftpUrlFor(absolutePathFor(filePathA)),
                        ftpUrlFor(absolutePathFor(filePathB)),
                        ftpUrlFor(absolutePathFor(filePathC)),
                        ftpUrlFor(absolutePathFor(filePathD))
                );
        assertThat(stringCaptor.getValue())
                .startsWith(outputPath + "/" + filePrefix)
                .endsWith(DownloadType.LIST.getExtension());
    }

    @Test
    public void directoryShouldBeListedAsTheFilesUnderIt() {
        final String directoryPath = "dir/";
        final String filePath = "file.zip";
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.LIST;
        request.filePaths = Arrays.asList(directoryPath, filePath);

        Mockito.when(fileOperations.fileExists(absolutePathFor(directoryPath)))
                .thenReturn(true);
        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath)))
                .thenReturn(true);
        Mockito.when(fileOperations.filesUnder(eq(absolutePathFor(directoryPath)), any()))
                .thenReturn(Stream.of(
                        absolutePathFor("dir/sub/b.tif"),
                        absolutePathFor("dir/a.tif")));
        Mockito.when(fileOperations.filesUnder(eq(absolutePathFor(filePath)), any()))
                .thenReturn(Stream.of(absolutePathFor(filePath)));

        processDummyJob(request);

        Mockito.verify(fileOperations)
                .writeUrlList(listCaptor.capture(), stringCaptor.capture());

        // The directory itself is not listed, only the files under it
        assertThat(listCaptor.getValue())
                .containsExactly(
                        ftpUrlFor(absolutePathFor("dir/a.tif")),
                        ftpUrlFor(absolutePathFor("dir/sub/b.tif")),
                        ftpUrlFor(absolutePathFor(filePath))
                );
    }

    @Test
    public void nonExistingFileShouldNotCauseExceptionIfAnyOtherFilesAreFound() {
        final String filePath1 = "file.zip";
        final String filePath2 = "doesnotexist.zip";
        final List<String> filePaths = Arrays.asList(filePath1, filePath2);
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = filePaths;

        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath1)))
                .thenReturn(true);
        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath2)))
                .thenReturn(false);

        DownloadJob job;
        try (LogCapture log = LogCapture.of(DownloadGenerator.class)) {
            job = processDummyJob(request);

            List<Line> errors = log.lines().stream()
                    .filter(line -> line.level().equals("ERROR"))
                    .toList();
            assertThat(errors).hasSize(1);
            assertThat(errors.get(0).message())
                    .contains(job.ID.substring(0, 8), absolutePathFor(filePath2));
        }

        assertThat(job.outputFilename)
                .startsWith(filePrefix)
                .endsWith(DownloadType.ZIP.getExtension());

        Mockito.verify(fileOperations)
                .fileExists(absolutePathFor(filePath1));
        Mockito.verify(fileOperations)
                .fileExists(absolutePathFor(filePath2));
        Mockito.verify(fileOperations)
                .zipper(eq(job), listCaptor.capture());

        assertThat(listCaptor.getValue())
                .hasSize(1)
                .contains(absolutePathFor(filePath1));
        assertThat(job.outputFilePath)
                .startsWith(outputPath + "/" + filePrefix)
                .endsWith(DownloadType.ZIP.getExtension());
    }

    @Test
    public void wildcardFilePathsShouldBeExpanded() {
        final String normalFilePath = "normal.zip";
        final String wildcardFilePath = "file*.zip";
        final List<String> filePaths = Arrays.asList(normalFilePath, wildcardFilePath);
        final String wildcardFilePathAsRegex = "file.*\\.zip";
        final List<String> matchingFiles = Arrays.asList(
                absolutePathFor("file1.zip"),
                absolutePathFor("file2.zip")
        );
        final int lastSeparatorIndex = inputPath.lastIndexOf('/');
        final String basePath = inputPath.substring(0, lastSeparatorIndex);

        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = filePaths;

        Mockito.when(fileOperations.fileExists(absolutePathFor(normalFilePath)))
                .thenReturn(true);
        Mockito.when(fileOperations.findFilenamesMatchingRegex(basePath, wildcardFilePathAsRegex))
                .thenReturn(matchingFiles);

        DownloadJob job;
        try (LogCapture log = LogCapture.of(DownloadGenerator.class)) {
            job = processDummyJob(request);

            assertThat(log.lines())
                    .extracting(Line::message)
                    .anyMatch(message -> message.contains(
                            "Resolved 2 requested paths to 3 existing paths, 0.0 GiB of the 15 GiB limit"));
        }

        assertThat(job.outputFilename)
                .startsWith(filePrefix)
                .endsWith(DownloadType.ZIP.getExtension());

        Mockito.verify(fileOperations)
                .fileExists(absolutePathFor(normalFilePath));
        Mockito.verify(fileOperations)
                .findFilenamesMatchingRegex(basePath, wildcardFilePathAsRegex);
        Mockito.verify(fileOperations)
                .zipper(eq(job), listCaptor.capture());

        assertThat(listCaptor.getValue())
                .hasSize(3)
                .contains(
                        absolutePathFor(normalFilePath),
                        matchingFiles.get(0),
                        matchingFiles.get(1)
                );
        assertThat(job.outputFilePath)
                .startsWith(outputPath + "/" + filePrefix)
                .endsWith(DownloadType.ZIP.getExtension());
    }

    @Test
    public void shouldThrowExceptionWhenNoFilesAreFound() {
        final String filePath = "file.zip";
        final List<String> filePaths = Collections.singletonList(filePath);
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = filePaths;

        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath)))
                .thenReturn(false);

        try (LogCapture log = LogCapture.of(DownloadGenerator.class)) {
            Assertions.assertThrows(DownloadRequestException.class, () -> {
                    processDummyJob(request);
            });

            // The missing file is logged before the job fails on having none
            assertThat(log.lines()).extracting(Line::level).containsExactly("ERROR");
        }
    }

    @Test
    public void wildcardWithoutMatchesShouldNameOnlyTheRequestedPath() {
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = Collections.singletonList("file*.zip");
        Mockito.when(fileOperations.findFilenamesMatchingRegex(anyString(), anyString()))
                .thenReturn(Collections.emptyList());

        try (LogCapture log = LogCapture.of(DownloadGenerator.class)) {
            // The message reaches the client, so it must not reveal the input root
            DownloadRequestException err = Assertions.assertThrows(DownloadRequestException.class, () -> {
                    processDummyJob(request);
            });
            assertThat(err.getMessage())
                    .isEqualTo("No files match the requested path file*.zip")
                    .doesNotContain(inputPath);

            // The log does, for whoever fixes it
            assertThat(log.lines()).extracting(Line::level).containsExactly("ERROR");
            assertThat(log.lines().get(0).message()).contains(absolutePathFor("file*.zip"));
        }
    }

    @Test
    public void requestOverTheSizeLimitShouldBeRefused() {
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = Collections.singletonList("big.zip");
        Mockito.when(fileOperations.fileExists(absolutePathFor("big.zip"))).thenReturn(true);
        generator.fileSizeOperations = Mockito.mock(FileSizeOperations.class);
        Mockito.when(generator.fileSizeOperations.count(anyList())).thenReturn(16L * 1024 * 1024 * 1024);

        FileSizesException err = Assertions.assertThrows(FileSizesException.class, () -> {
                processDummyJob(request);
        });
        assertThat(err.getMessage())
                .isEqualTo("The requested files total 16.0 GiB, over the 15 GiB limit");
        Mockito.verify(fileOperations, Mockito.never()).zipper(any(), anyList());
    }

    @Test
    public void requestJustOverTheSizeLimitShouldNotReadAsEqualToIt() {
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = Collections.singletonList("big.zip");
        Mockito.when(fileOperations.fileExists(absolutePathFor("big.zip"))).thenReturn(true);
        generator.fileSizeOperations = Mockito.mock(FileSizeOperations.class);
        // 15 GiB and 40 MiB
        Mockito.when(generator.fileSizeOperations.count(anyList())).thenReturn((15L * 1024 + 40) * 1024 * 1024);

        FileSizesException err = Assertions.assertThrows(FileSizesException.class, () -> {
                processDummyJob(request);
        });
        assertThat(err.getMessage())
                .isEqualTo("The requested files total 15.1 GiB, over the 15 GiB limit");
    }

    @Test
    public void pathOutsideTheArchiveShouldBeRejected() {
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = Collections.singletonList("../etc/passwd");

        // The message reaches the client, so it must not reveal the input root
        DownloadRequestException err = Assertions.assertThrows(DownloadRequestException.class, () -> {
                processDummyJob(request);
        });
        assertThat(err.getMessage())
                .isEqualTo("Requested path is outside the archive: ../etc/passwd")
                .doesNotContain(inputPath);
        Mockito.verifyNoInteractions(fileOperations);
    }

    @Test
    public void wildcardOutsideTheArchiveShouldBeRejected() {
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.LIST;
        request.filePaths = Collections.singletonList("../etc/pass*");

        Assertions.assertThrows(DownloadRequestException.class, () -> {
                processDummyJob(request);
        });
        Mockito.verifyNoInteractions(fileOperations);
    }

    @Test
    public void siblingDirectorySharingTheArchivePrefixShouldBeRejected() {
        // The input path is /foo/, and /foobar/ starts with the same characters
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = Collections.singletonList("../foobar/file.zip");

        Assertions.assertThrows(DownloadRequestException.class, () -> {
                processDummyJob(request);
        });
        Mockito.verifyNoInteractions(fileOperations);
    }

    @Test
    public void exceptionsInFindFilenamesShouldBePropagated() {
        final String wildcardFilePath = "file*.zip";
        final List<String> filePaths = Collections.singletonList(wildcardFilePath);
        final String wildcardFilePathAsRegex = "file.*\\.zip";
        final int lastSeparatorIndex = inputPath.lastIndexOf('/');
        final String basePath = inputPath.substring(0, lastSeparatorIndex);
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = filePaths;

        Mockito.when(fileOperations.findFilenamesMatchingRegex(basePath, wildcardFilePathAsRegex))
                .thenThrow(new FileOperationException(new IOException()));

        Assertions.assertThrows(FileOperationException.class, () -> {
                processDummyJob(request);
        });
    }

    @Test
    public void exceptionsInWritingOutputShouldBePropagated() {
        final String filePath = "file.zip";
        final List<String> filePaths = Collections.singletonList(filePath);
        DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        request.filePaths = filePaths;

        Mockito.when(fileOperations.fileExists(absolutePathFor(filePath)))
                .thenReturn(true);
        Mockito.doThrow(new FileOperationException(new IOException()))
                .when(fileOperations).zipper(any(), anyList());

        Assertions.assertThrows(FileOperationException.class, () -> {
                processDummyJob(request);
        });
    }

    private String absolutePathFor(String filePath) {
        return String.format("%s%s", inputPath, filePath);
    }

    private String ftpUrlFor(String absolutePath) {
        return String.format("%s%s", ftpBaseUrl, absolutePath);
    }

    // Every path is a plain file, so the walk returns just the path itself
    private void filesStandForThemselves() {
        Mockito.when(fileOperations.filesUnder(anyString(), any()))
                .thenAnswer(invocation -> Stream.of(invocation.getArgument(0, String.class)));
    }

    @Test
    public void shouldLogAndNotErrorIfGeneratingDoesNotThrow() {

        // Dummy request
        final DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;

        // Start processing but fake generation success
        Mockito.doNothing()
                .when(generator).generate(any(DownloadJob.class));
        DownloadJob job = processDummyJob(request);

        // Ensure we don't have errors and we used the logging service
        assert(job.error).isEmpty();
        Mockito.verify(logService).log(request);
    }

    @Test
    public void failedJobShouldNotBeLoggedToStatistics() {

        // Make generation throw
        Mockito.doThrow(new FileOperationException(new IOException("oops")))
                .when(generator).generate(any());

        final DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;

        // The failure propagates to DownloadService, which records it on the job
        Assertions.assertThrows(FileOperationException.class, () -> {
                processDummyJob(request);
        });
        Mockito.verifyNoInteractions(logService);
    }

    @Test
    public void failedStatisticsWriteShouldNotFailTheJob() {
        final DownloadRequest request = new DownloadRequest();
        request.downloadType = DownloadType.ZIP;
        Mockito.doNothing()
                .when(generator).generate(any(DownloadJob.class));
        RuntimeException failure = new RuntimeException("database down");
        Mockito.doThrow(failure).when(logService).log(request);

        try (LogCapture log = LogCapture.of(DownloadGenerator.class)) {
            DownloadJob job = processDummyJob(request);

            // The package is complete, so it stays available
            assertThat(job.processing()).isFalse();
            assertThat(log.lines())
                    .filteredOn(line -> line.level().equals("ERROR"))
                    .extracting(Line::thrown)
                    .containsExactly(failure);
        }
    }

}
