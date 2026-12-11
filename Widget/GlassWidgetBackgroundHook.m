//
//  GlassWidgetBackgroundHook.m
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/12/11.
//

#import <Foundation/Foundation.h>
#import <objc/message.h>
#import <objc/runtime.h>
#import <stdatomic.h>
#import <stdint.h>

#if !__has_feature(objc_arc)
#error "GlassWidgetBackgroundHook.m must be compiled with ARC enabled."
#endif

#ifndef ENABLE_GLASS_WIDGET_HOOK
#define ENABLE_GLASS_WIDGET_HOOK 1
#endif

static _Atomic BOOL xrcGlassWidgetHookActive = NO;

int32_t XRCGlassWidgetBackgroundHookIsActive(void) {
#if ENABLE_GLASS_WIDGET_HOOK
    return atomic_load(&xrcGlassWidgetHookActive) ? 1 : 0;
#else
    return 0;
#endif
}

#if ENABLE_GLASS_WIDGET_HOOK

static NSString *const XRCGlassBalanceWidgetKind = @"XiaoRiChangGlassBalances";

static BOOL XRCSetDescriptorBool(id obj, const char *selectorName, BOOL value) {
    SEL sel = sel_registerName(selectorName);
    if (![obj respondsToSelector:sel]) {
        return NO;
    }
    ((void (*)(id, SEL, BOOL))objc_msgSend)(obj, sel, value);
    return YES;
}

static BOOL XRCSetDescriptorUInt(id obj, const char *selectorName, NSUInteger value) {
    SEL sel = sel_registerName(selectorName);
    if (![obj respondsToSelector:sel]) {
        return NO;
    }
    ((void (*)(id, SEL, NSUInteger))objc_msgSend)(obj, sel, value);
    return YES;
}

static id XRCPatchSingleDescriptor(id descriptor, BOOL *failed) {
    SEL kindSel = sel_registerName("kind");
    if (![descriptor respondsToSelector:kindSel]) {
        return descriptor;
    }
    NSString *kind = ((id (*)(id, SEL))objc_msgSend)(descriptor, kindSel);
    if (![kind isKindOfClass:[NSString class]] || ![kind isEqualToString:XRCGlassBalanceWidgetKind]) {
        return descriptor;
    }
    if (![descriptor respondsToSelector:@selector(mutableCopyWithZone:)]) {
        if (failed) *failed = YES;
        return descriptor;
    }
    id mutableDescriptor = [descriptor mutableCopy];
    BOOL ok = YES;
    ok = XRCSetDescriptorBool(mutableDescriptor, "setBackgroundRemovable:", YES) && ok;
    ok = XRCSetDescriptorBool(mutableDescriptor, "setTransparent:", YES) && ok;
    ok = XRCSetDescriptorBool(mutableDescriptor, "setSupportsVibrantContent:", YES) && ok;
    ok = XRCSetDescriptorUInt(mutableDescriptor, "setPreferredBackgroundStyle:", 2) && ok;
    if (!ok) {
        if (failed) *failed = YES;
        return descriptor;
    }
    return mutableDescriptor;
}

static NSArray *XRCPatchDescriptorArray(NSArray *descriptors, BOOL *failed) {
    if (![descriptors isKindOfClass:[NSArray class]]) {
        return descriptors;
    }
    NSMutableArray *patched = [NSMutableArray arrayWithCapacity:descriptors.count];
    for (id descriptor in descriptors) {
        [patched addObject:XRCPatchSingleDescriptor(descriptor, failed)];
    }
    return [patched copy];
}

@interface XRCDescriptorFetchResult : NSObject <NSSecureCoding> {
    NSArray *_activityDescriptors;
    NSArray *_controlDescriptors;
    NSArray *_widgetDescriptors;
    BOOL _patchFailed;
}
@property (nonatomic, readonly) BOOL patchFailed;
@end

@implementation XRCDescriptorFetchResult

+ (BOOL)supportsSecureCoding {
    return YES;
}

- (instancetype)initWithCoder:(NSCoder *)coder {
    self = [super init];
    if (!self) {
        return nil;
    }
    Class baseClass = objc_lookUpClass("CHSBaseDescriptor");
    Class controlClass = objc_lookUpClass("CHSControlDescriptor");
    Class widgetClass = objc_lookUpClass("CHSWidgetDescriptor");

    NSMutableSet *activityClasses = [NSMutableSet setWithObject:NSArray.class];
    if (baseClass) [activityClasses addObject:baseClass];
    NSMutableSet *controlClasses = [NSMutableSet setWithObject:NSArray.class];
    if (controlClass) [controlClasses addObject:controlClass];
    NSMutableSet *widgetClasses = [NSMutableSet setWithObject:NSArray.class];
    if (widgetClass) [widgetClasses addObject:widgetClass];

    _activityDescriptors = [coder decodeObjectOfClasses:activityClasses forKey:@"activityDescriptors"];
    _controlDescriptors = [coder decodeObjectOfClasses:controlClasses forKey:@"controlDescriptors"];
    NSArray *widgets = [coder decodeObjectOfClasses:widgetClasses forKey:@"widgetDescriptors"];

    BOOL failed = NO;
    _widgetDescriptors = XRCPatchDescriptorArray(widgets, &failed);
    _patchFailed = failed;
    return self;
}

- (void)encodeWithCoder:(NSCoder *)coder {
    [coder encodeObject:_activityDescriptors forKey:@"activityDescriptors"];
    [coder encodeObject:_controlDescriptors forKey:@"controlDescriptors"];
    [coder encodeObject:_widgetDescriptors forKey:@"widgetDescriptors"];
}

@end

static id XRCPatchFetchResult(id result) {
    if (!result) {
        return result;
    }
    @try {
        if ([result isKindOfClass:[NSArray class]]) {
            BOOL failed = NO;
            NSArray *patched = XRCPatchDescriptorArray((NSArray *)result, &failed);
            if (failed) {
                atomic_store(&xrcGlassWidgetHookActive, NO);
                return result;
            }
            return patched ?: result;
        }

        Class wkResultClass = objc_lookUpClass("_TtC9WidgetKit21DescriptorFetchResult");
        if (!wkResultClass) {
            atomic_store(&xrcGlassWidgetHookActive, NO);
            return result;
        }

        NSKeyedArchiver *archiver = [[NSKeyedArchiver alloc] initRequiringSecureCoding:YES];
        [result encodeWithCoder:archiver];
        [archiver finishEncoding];

        NSError *error = nil;
        NSKeyedUnarchiver *unarchiver = [[NSKeyedUnarchiver alloc] initForReadingFromData:archiver.encodedData error:&error];
        if (error || !unarchiver) {
            atomic_store(&xrcGlassWidgetHookActive, NO);
            return result;
        }
        XRCDescriptorFetchResult *intermediate = [[XRCDescriptorFetchResult alloc] initWithCoder:unarchiver];
        [unarchiver finishDecoding];
        if (!intermediate || intermediate.patchFailed) {
            atomic_store(&xrcGlassWidgetHookActive, NO);
            return result;
        }

        NSKeyedArchiver *rearchiver = [[NSKeyedArchiver alloc] initRequiringSecureCoding:YES];
        [intermediate encodeWithCoder:rearchiver];
        [rearchiver finishEncoding];

        error = nil;
        NSKeyedUnarchiver *reunarchiver = [[NSKeyedUnarchiver alloc] initForReadingFromData:rearchiver.encodedData error:&error];
        if (error || !reunarchiver) {
            atomic_store(&xrcGlassWidgetHookActive, NO);
            return result;
        }
        id patched = [(id)[wkResultClass alloc] initWithCoder:reunarchiver];
        [reunarchiver finishDecoding];
        if (!patched) {
            atomic_store(&xrcGlassWidgetHookActive, NO);
            return result;
        }
        return patched;
    } @catch (NSException *exception) {
        (void)exception;
        atomic_store(&xrcGlassWidgetHookActive, NO);
        return result;
    }
}

typedef void (*XRCGetDescriptorsIMP)(id, SEL, void (^)(id));

static XRCGetDescriptorsIMP xrcOriginalGetAllDescriptors = NULL;
static XRCGetDescriptorsIMP xrcOriginalGetCurrentDescriptors = NULL;

static void XRCGetAllCurrentDescriptors(id self, SEL _cmd, void (^completion)(id)) {
    if (!xrcOriginalGetAllDescriptors) {
        return;
    }
    xrcOriginalGetAllDescriptors(self, _cmd, ^(id result) {
        if (completion) {
            completion(XRCPatchFetchResult(result));
        }
    });
}

static void XRCGetCurrentDescriptors(id self, SEL _cmd, void (^completion)(id)) {
    if (!xrcOriginalGetCurrentDescriptors) {
        return;
    }
    xrcOriginalGetCurrentDescriptors(self, _cmd, ^(id result) {
        if (completion) {
            completion(XRCPatchFetchResult(result));
        }
    });
}

@interface XRCGlassWidgetBackgroundHook : NSObject
@end

@implementation XRCGlassWidgetBackgroundHook

+ (void)load {
    Class exportedClass = objc_lookUpClass("_TtCC9WidgetKit24WidgetExtensionXPCServer14ExportedObject");
    Class fetchResultClass = objc_lookUpClass("_TtC9WidgetKit21DescriptorFetchResult");
    Class widgetDescriptorClass = objc_lookUpClass("CHSWidgetDescriptor");
    if (!exportedClass || !widgetDescriptorClass) {
        atomic_store(&xrcGlassWidgetHookActive, NO);
        return;
    }

    Class mutableDescriptorClass = objc_lookUpClass("CHSMutableWidgetDescriptor");
    if (mutableDescriptorClass) {
        BOOL hasAllSetters =
            [mutableDescriptorClass instancesRespondToSelector:sel_registerName("setBackgroundRemovable:")] &&
            [mutableDescriptorClass instancesRespondToSelector:sel_registerName("setTransparent:")] &&
            [mutableDescriptorClass instancesRespondToSelector:sel_registerName("setSupportsVibrantContent:")] &&
            [mutableDescriptorClass instancesRespondToSelector:sel_registerName("setPreferredBackgroundStyle:")];
        if (!hasAllSetters) {
            atomic_store(&xrcGlassWidgetHookActive, NO);
            return;
        }
    }

    BOOL hooked = NO;
    Method getAllMethod = fetchResultClass
        ? class_getInstanceMethod(exportedClass, sel_registerName("getAllCurrentDescriptorsWithCompletion:"))
        : NULL;
    if (getAllMethod) {
        xrcOriginalGetAllDescriptors = (XRCGetDescriptorsIMP)method_getImplementation(getAllMethod);
        method_setImplementation(getAllMethod, (IMP)XRCGetAllCurrentDescriptors);
        hooked = YES;
    }

    Method getCurrentMethod = class_getInstanceMethod(exportedClass, sel_registerName("getCurrentDescriptorsWithCompletion:"));
    if (getCurrentMethod) {
        xrcOriginalGetCurrentDescriptors = (XRCGetDescriptorsIMP)method_getImplementation(getCurrentMethod);
        method_setImplementation(getCurrentMethod, (IMP)XRCGetCurrentDescriptors);
        hooked = YES;
    }

    atomic_store(&xrcGlassWidgetHookActive, hooked);
}

@end

#endif
