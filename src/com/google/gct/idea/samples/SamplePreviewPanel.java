/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.gct.idea.samples;

import com.appspot.gsamplesindex.samplesindex.model.Sample;
import com.appspot.gsamplesindex.samplesindex.model.Screenshot;
import com.google.api.client.util.Lists;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.List;

/**
 * Panel that draws a list of images vertically stacked, handles resizing by scaling the images
 */
public class SamplePreviewPanel extends JPanel implements ComponentListener {
  private List<BufferedImage> myImages = Lists.newArrayList();
  private List<Image> myScaledImages = Lists.newArrayList();
  private int myHeight = 0;
  private static int PADDING = 5;

  public SamplePreviewPanel() {
    addComponentListener(this);
  }

  /**
   * Set the sample, so the Panel can extract the screenshots
   */
  public void setSample(Sample sample) {
    myImages.clear();
    if(sample != null && sample.getScreenshots() != null) {
      for (Screenshot screenshot : sample.getScreenshots()) {
        try {
          myImages.add(ImageIO.read(new URL(screenshot.getLink())));
        }
        catch (MalformedURLException e) {
          // don't add screenshot
        }
        catch (IOException e) {
          // don't add screenshot
        }
      }
    }
    scaleImages();
    revalidate();
    repaint();
  }

  @Override
  protected void paintComponent(Graphics g) {
    super.paintComponent(g);
    int yPos = 0;
    for (Image img : myScaledImages) {
      g.drawImage(img, 0, yPos, null);
      yPos += img.getHeight(null) + PADDING;
    }
  }

  /**
   * Override preferred size because we are overriding painting, this is required to get scrolling to work correctly
   */
  @Override
  public Dimension getPreferredSize() {
    return new Dimension(this.getWidth(), myHeight);
  }

  /**
   * scales images to fit the width of the panel
   */
  private void scaleImages() {
    myHeight = 0;
    myScaledImages.clear();
    for (BufferedImage img : myImages) {
      int yScaled = img.getHeight() * this.getWidth() / img.getWidth();
      myScaledImages.add(img.getScaledInstance(this.getWidth(), yScaled, Image.SCALE_SMOOTH));
      myHeight += yScaled + PADDING;
    }
  }

  @Override
  public void componentResized(ComponentEvent e) {
    scaleImages();
  }

  @Override
  public void componentMoved(ComponentEvent e) {
    // ignored
  }

  @Override
  public void componentShown(ComponentEvent e) {
    // ignored
  }

  @Override
  public void componentHidden(ComponentEvent e) {
    // ignored
  }
}
