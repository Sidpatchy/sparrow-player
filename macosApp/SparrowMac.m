#import <AppKit/AppKit.h>
#import <MediaPlayer/MediaPlayer.h>
#import <Security/Security.h>
#include <jni.h>

#define JNI_NAME(method) Java_com_sidpatchy_sparrow_player_MacPlatform_##method

static NSString *javaString(JNIEnv *env, jstring value) {
    if (value == NULL) return nil;
    const jchar *characters = (*env)->GetStringChars(env, value, NULL);
    if (characters == NULL) return nil;
    NSString *result = [NSString stringWithCharacters:characters length:(NSUInteger)(*env)->GetStringLength(env, value)];
    (*env)->ReleaseStringChars(env, value, characters);
    return result;
}

static NSData *javaBytes(JNIEnv *env, jbyteArray value) {
    if (value == NULL) return nil;
    NSMutableData *data = [NSMutableData dataWithLength:(NSUInteger)(*env)->GetArrayLength(env, value)];
    (*env)->GetByteArrayRegion(env, value, 0, (jsize)data.length, data.mutableBytes);
    return data;
}

static NSDictionary *credentialQuery(NSString *account) {
    if (account == nil) return nil;
    return @{
        (__bridge id)kSecClass: (__bridge id)kSecClassGenericPassword,
        (__bridge id)kSecAttrService: @"com.sidpatchy.sparrow.player.sign-in",
        (__bridge id)kSecAttrAccount: account,
        (__bridge id)kSecUseDataProtectionKeychain: @YES,
    };
}

JNIEXPORT jbyteArray JNICALL JNI_NAME(readCredential)(JNIEnv *env, jobject self, jstring account) {
    @autoreleasepool {
        NSMutableDictionary *query = [credentialQuery(javaString(env, account)) mutableCopy];
        if (query == nil) return NULL;
        query[(__bridge id)kSecMatchLimit] = (__bridge id)kSecMatchLimitOne;
        query[(__bridge id)kSecReturnData] = @YES;
        CFTypeRef value = NULL;
        if (SecItemCopyMatching((__bridge CFDictionaryRef)query, &value) != errSecSuccess) return NULL;
        NSData *secret = CFBridgingRelease(value);
        jbyteArray result = (*env)->NewByteArray(env, (jsize)secret.length);
        if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize)secret.length, secret.bytes);
        return result;
    }
}

JNIEXPORT void JNICALL JNI_NAME(saveCredential)(JNIEnv *env, jobject self, jstring account, jbyteArray value) {
    @autoreleasepool {
        NSDictionary *query = credentialQuery(javaString(env, account));
        NSData *secret = javaBytes(env, value);
        if (query == nil || secret == nil) return;
        NSDictionary *update = @{(__bridge id)kSecValueData: secret};
        if (SecItemUpdate((__bridge CFDictionaryRef)query, (__bridge CFDictionaryRef)update) == errSecItemNotFound) {
            NSMutableDictionary *item = [query mutableCopy];
            [item addEntriesFromDictionary:update];
            item[(__bridge id)kSecAttrAccessible] = (__bridge id)kSecAttrAccessibleWhenUnlocked;
            if (SecItemAdd((__bridge CFDictionaryRef)item, NULL) == errSecDuplicateItem)
                SecItemUpdate((__bridge CFDictionaryRef)query, (__bridge CFDictionaryRef)update);
        }
    }
}

JNIEXPORT void JNICALL JNI_NAME(clearCredential)(JNIEnv *env, jobject self, jstring account) {
    @autoreleasepool {
        NSDictionary *query = credentialQuery(javaString(env, account));
        if (query != nil) SecItemDelete((__bridge CFDictionaryRef)query);
    }
}

JNIEXPORT jboolean JNICALL JNI_NAME(reduceMotion)(JNIEnv *env, jobject self) {
    @autoreleasepool {
        return NSWorkspace.sharedWorkspace.accessibilityDisplayShouldReduceMotion;
    }
}

@interface SparrowRemoteCommands : NSObject
- (instancetype)initWithEnv:(JNIEnv *)env target:(jobject)target;
- (MPRemoteCommandHandlerStatus)send:(const char *)action value:(double)value;
@end

@implementation SparrowRemoteCommands {
    JavaVM *_vm;
    jobject _target;
    jmethodID _dispatch;
}

- (instancetype)initWithEnv:(JNIEnv *)env target:(jobject)target {
    self = [super init];
    if (self != nil) {
        if ((*env)->GetJavaVM(env, &_vm) != JNI_OK) return nil;
        jclass type = (*env)->GetObjectClass(env, target);
        if (type == NULL) return nil;
        _dispatch = (*env)->GetMethodID(env, type, "dispatch", "(Ljava/lang/String;D)V");
        (*env)->DeleteLocalRef(env, type);
        if (_dispatch == NULL) return nil;
        _target = (*env)->NewGlobalRef(env, target);
        if (_target == NULL) return nil;
    }
    return self;
}

- (MPRemoteCommandHandlerStatus)send:(const char *)action value:(double)value {
    JNIEnv *env = NULL;
    jint status = (*_vm)->GetEnv(_vm, (void **)&env, JNI_VERSION_1_8);
    BOOL attached = status == JNI_EDETACHED &&
        (*_vm)->AttachCurrentThreadAsDaemon(_vm, (void **)&env, NULL) == JNI_OK;
    if (env == NULL) return MPRemoteCommandHandlerStatusCommandFailed;
    jstring name = (*env)->NewStringUTF(env, action);
    if (name != NULL) {
        (*env)->CallVoidMethod(env, _target, _dispatch, name, value);
        (*env)->DeleteLocalRef(env, name);
    }
    BOOL failed = name == NULL || (*env)->ExceptionCheck(env);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attached) (*_vm)->DetachCurrentThread(_vm);
    return failed ? MPRemoteCommandHandlerStatusCommandFailed : MPRemoteCommandHandlerStatusSuccess;
}

- (void)dealloc {
    if (_target == NULL) return;
    JNIEnv *env = NULL;
    jint status = (*_vm)->GetEnv(_vm, (void **)&env, JNI_VERSION_1_8);
    BOOL attached = status == JNI_EDETACHED &&
        (*_vm)->AttachCurrentThreadAsDaemon(_vm, (void **)&env, NULL) == JNI_OK;
    if (env != NULL) (*env)->DeleteGlobalRef(env, _target);
    if (attached) (*_vm)->DetachCurrentThread(_vm);
}
@end

// MediaPlayer state and command registration belong to the AppKit main queue.
static NSArray<MPRemoteCommand *> *boundCommands;
static NSArray *commandTokens;
static NSDictionary *metadata;
static NSString *requestedArtwork;
static NSString *loadedArtwork;
static MPMediaItemArtwork *cover;

static void publishNowPlaying(void) {
    NSMutableDictionary *info = [metadata mutableCopy];
    if (cover != nil && [requestedArtwork isEqualToString:loadedArtwork])
        info[MPMediaItemPropertyArtwork] = cover;
    MPNowPlayingInfoCenter *center = MPNowPlayingInfoCenter.defaultCenter;
    center.nowPlayingInfo = info;
    if (info == nil) center.playbackState = MPNowPlayingPlaybackStateStopped;
    else center.playbackState = [info[MPNowPlayingInfoPropertyPlaybackRate] doubleValue] > 0
        ? MPNowPlayingPlaybackStatePlaying : MPNowPlayingPlaybackStatePaused;
}

static void stopMediaSession(void) {
    [boundCommands enumerateObjectsUsingBlock:^(MPRemoteCommand *command, NSUInteger index, BOOL *stop) {
        [command removeTarget:commandTokens[index]];
    }];
    boundCommands = nil;
    commandTokens = nil;
    metadata = nil;
    requestedArtwork = nil;
    loadedArtwork = nil;
    cover = nil;
    publishNowPlaying();
}

JNIEXPORT void JNICALL JNI_NAME(startMediaSession)(JNIEnv *env, jobject self, jobject target) {
    @autoreleasepool {
        SparrowRemoteCommands *receiver = [[SparrowRemoteCommands alloc] initWithEnv:env target:target];
        if (receiver == nil) return;
        dispatch_async(dispatch_get_main_queue(), ^{
            if (commandTokens != nil) stopMediaSession();
            MPRemoteCommandCenter *center = MPRemoteCommandCenter.sharedCommandCenter;
            boundCommands = @[center.playCommand, center.pauseCommand, center.togglePlayPauseCommand,
                center.nextTrackCommand, center.previousTrackCommand, center.changePlaybackPositionCommand];
            const char *actions[] = {"play", "pause", "toggle", "next", "previous", "seekto"};
            NSMutableArray *tokens = [NSMutableArray arrayWithCapacity:boundCommands.count];
            for (NSUInteger i = 0; i < boundCommands.count; ++i) {
                const char *action = actions[i];
                [tokens addObject:[boundCommands[i] addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
                    double time = [event isKindOfClass:MPChangePlaybackPositionCommandEvent.class]
                        ? ((MPChangePlaybackPositionCommandEvent *)event).positionTime : 0.0;
                    return [receiver send:action value:time];
                }]];
            }
            commandTokens = tokens;
        });
    }
}

JNIEXPORT void JNICALL JNI_NAME(stopMediaSession)(JNIEnv *env, jobject self) {
    dispatch_async(dispatch_get_main_queue(), ^{ stopMediaSession(); });
}

JNIEXPORT void JNICALL JNI_NAME(setMediaArtwork)(JNIEnv *env, jobject self, jstring key, jbyteArray bytes) {
    @autoreleasepool {
        NSString *name = javaString(env, key);
        NSData *data = javaBytes(env, bytes);
        if (name == nil || data == nil) return;
        dispatch_async(dispatch_get_main_queue(), ^{
            if (commandTokens == nil) return;
            NSImage *image = [[NSImage alloc] initWithData:data];
            cover = image == nil ? nil : [[MPMediaItemArtwork alloc] initWithBoundsSize:image.size
                requestHandler:^NSImage *(CGSize size) { return image; }];
            loadedArtwork = name;
            publishNowPlaying();
        });
    }
}

JNIEXPORT void JNICALL JNI_NAME(setNowPlaying)(JNIEnv *env, jobject self, jstring title,
    jstring artist, jstring album, jstring artwork, jdouble duration, jdouble position,
    jboolean playing, jboolean previous, jboolean next) {
    @autoreleasepool {
        NSString *trackName = javaString(env, title);
        NSString *artistName = javaString(env, artist);
        NSString *albumName = javaString(env, album);
        NSString *artworkKey = javaString(env, artwork);
        dispatch_async(dispatch_get_main_queue(), ^{
            if (commandTokens == nil) return;
            metadata = trackName == nil ? nil : @{
                MPMediaItemPropertyTitle: trackName,
                MPMediaItemPropertyArtist: artistName ?: @"",
                MPMediaItemPropertyAlbumTitle: albumName ?: @"",
                MPMediaItemPropertyPlaybackDuration: @(duration),
                MPNowPlayingInfoPropertyElapsedPlaybackTime: @(position),
                MPNowPlayingInfoPropertyPlaybackRate: @(playing ? 1.0 : 0.0),
            };
            requestedArtwork = artworkKey;
            MPRemoteCommandCenter *center = MPRemoteCommandCenter.sharedCommandCenter;
            center.playCommand.enabled = trackName != nil && !playing;
            center.pauseCommand.enabled = trackName != nil && playing;
            center.togglePlayPauseCommand.enabled = trackName != nil;
            center.previousTrackCommand.enabled = previous;
            center.nextTrackCommand.enabled = next;
            center.changePlaybackPositionCommand.enabled = trackName != nil && duration > 0;
            publishNowPlaying();
        });
    }
}
