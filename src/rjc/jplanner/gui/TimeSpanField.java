/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.gui;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.table.control.ButtonField;
import rjc.table.signal.ObservableStatus.Level;

/*************************************************************************************************/
/***************************** Spin control for entering time-spans ******************************/
/*************************************************************************************************/

public class TimeSpanField extends ButtonField
{
  private final DecimalFormat m_format;            // format numeric values from the spin control
  private TimeSpan            m_span;              // last valid time-span, null when blank
  private Unit                m_unit  = Unit.DAYS; // selected unit, retained while blank
  private boolean             m_updating;          // suppress parsing while normalising text
  private boolean             m_valid = true;      // current text is valid, including blank input
  private final boolean       m_workTarget;        // only fixed-work units

  private static String       WORK_UNITS;

  /**************************************** constructor ******************************************/
  public TimeSpanField()
  {
    // create a control for general time-span inputs
    WORK_UNITS = "Work units are seconds (S), minutes (M), hours (H) and equivalent resource-days (d).";
    this( false );
  }

  /**************************************** constructor ******************************************/
  private TimeSpanField( boolean workTarget )
  {
    // retain the standard spin controls and explain the Work units where applicable
    m_workTarget = workTarget;
    if ( m_workTarget )
      setTooltip( new Tooltip(
          WORK_UNITS + "\nResource-days accrue according to the assigned resources' calendars and day weights." ) );
    setRange( 0, 9999 );
    setButtonType( ButtonType.UP_DOWN );

    m_format = new DecimalFormat( "0", DecimalFormatSymbols.getInstance( Locale.ROOT ) );

    textProperty().addListener( ( property, oldText, newText ) -> checkText() );
    focusedProperty().addListener( ( property, oldFocus, newFocus ) -> checkFocus( newFocus ) );
    setValue( new TimeSpan( "0d" ) );

    // ensure caret and anchor positions stay in the number, including when no suffix is shown
    caretPositionProperty().addListener( ( property, oldPos, newPos ) ->
    {
      int maxPos = numberEnd();
      if ( newPos.intValue() > maxPos )
        positionCaret( maxPos );
    } );

    anchorProperty().addListener( ( property, oldPos, newPos ) ->
    {
      int maxPos = numberEnd();
      if ( newPos.intValue() > maxPos )
        selectRange( maxPos, getCaretPosition() );
    } );

    // a unit shortcut changes units without inserting a letter into the number
    addEventFilter( KeyEvent.KEY_TYPED, event ->
    {
      String text = event.getCharacter();
      if ( text.length() == 1 && Unit.fromChar( text.charAt( 0 ) ) != null )
      {
        setValue( text );
        event.consume();
      }
    } );

    // restore the last valid value on Escape; the table editor handles cancellation of the edit
    addEventFilter( KeyEvent.KEY_PRESSED, event ->
    {
      if ( event.getCode() == KeyCode.ESCAPE )
        setValue( m_span );
    } );
  }

  /****************************************** forWork ********************************************/
  public static TimeSpanField forWork()
  {
    // create a control for entering fixed-work targets
    return new TimeSpanField( true );
  }

  /***************************************** numberEnd *******************************************/
  private int numberEnd()
  {
    // getValue also handles malformed text that does not contain the current suffix
    return getValue().length();
  }

  /***************************************** checkFocus ******************************************/
  private void checkFocus( boolean newFocus )
  {
    // retain errors until the owning editor has decided whether the edit can be committed
    if ( !m_valid || getStatus() != null && getStatus().isError() )
      return;
    if ( newFocus )
      showStatus();
    else
    {
      setValue( m_span );
      if ( getStatus() != null && !getStatus().isError() )
        getStatus().clear();
    }
  }

  /****************************************** checkText ******************************************/
  private void checkText()
  {
    if ( m_updating )
      return;

    // separate the unit from the editable number, retaining unfinished decimals such as 1.
    String number = getText() == null ? "" : getText().replaceAll( "\\s+", "" );
    Unit unit = number.isEmpty() ? null : Unit.fromChar( number.charAt( number.length() - 1 ) );

    if ( unit != null )
      number = number.substring( 0, number.length() - 1 );
    if ( number.equalsIgnoreCase( "None" ) )
      number = "";
    m_valid = number.matches( "[0-9]*\\.?[0-9]*" );

    if ( m_valid )
    {
      Unit selectedUnit = unit == null ? m_unit : unit;
      if ( m_workTarget && !isWorkUnit( selectedUnit ) )
      {
        // reject the candidate while preserving the last valid work quantity and unit
        m_valid = false;
        showStatus();
        return;
      }

      number = number.replaceFirst( "^0+(?=[0-9])", "" );
      try
      {
        m_span = number.isEmpty() ? null : new TimeSpan( number + selectedUnit.abbreviation() );
      }
      catch ( IllegalArgumentException exception )
      {
        // reject out-of-range text while keeping the last valid value for Escape
        m_valid = false;
        showStatus();
        return;
      }
      m_unit = selectedUnit;

      // save the value before notifying owners; changing ButtonField's suffix does not rewrite text
      setPrefixSuffix( null, m_span == null ? "" : " " + m_unit.abbreviation() );
      int caret = getCaretPosition();
      int anchor = getAnchor();
      m_updating = true;
      try
      {
        // setting even identical text resets JavaFX's text undo history
        String text = number + getSuffix();
        if ( !text.equals( getText() ) )
          setText( text );
        selectRange( Math.min( anchor, number.length() ), Math.min( caret, number.length() ) );
      }
      finally
      {
        m_updating = false;
      }
    }

    // report after formatting, before the owner's text listener applies its validation rules
    showStatus();
  }

  /***************************************** isWorkUnit ******************************************/
  private static boolean isWorkUnit( Unit unit )
  {
    // allow clock-time units and equivalent resource-days for Work
    return switch ( unit )
    {
      case SECONDS, MINUTES, HOURS, DAYS -> true;
      default -> false;
    };
  }

  /***************************************** showStatus ******************************************/
  private void showStatus()
  {
    // malformed text retains the last valid time-span for recovery, but must report an error
    if ( getStatus() != null )
    {
      if ( m_valid )
        getStatus().update( Level.INFO, m_span == null ? "" : m_span.toStringLong() );
      else
        getStatus().update( Level.ERROR, m_workTarget ? "Invalid Work target. " + WORK_UNITS : "Invalid duration" );
    }
  }

  /***************************************** isAllowed *******************************************/
  @Override
  public boolean isAllowed( String text )
  {
    // use the remembered unit even when changing units on an already blank field
    return text.matches( "[0-9]{0,6}" + ( m_unit == Unit.SECONDS ? "" : "(\\.[0-9]{0,2})?" ) + getSuffix() );
  }

  /***************************************** replaceText *****************************************/
  @Override
  public void replaceText( int start, int end, String text )
  {
    String candidate = getText().substring( 0, start ) + text + getText().substring( end );
    String number = candidate.endsWith( getSuffix() )
        ? candidate.substring( 0, candidate.length() - getSuffix().length() )
        : candidate;
    String compact = text.replaceAll( "\\s+", "" );

    // allow None to be typed progressively, keeping incomplete text invalid until it is finished
    if ( !number.isEmpty() && number.length() <= 4 && "None".regionMatches( true, 0, number, 0, number.length() ) )
      candidate = number;
    // a complete pasted time-span replaces the existing suffix and retains paste rounding
    else if ( start == 0 && end >= numberEnd()
        && ( compact.equalsIgnoreCase( "None" ) || compact.matches( "[0-9.].*[SMHdwmy]" ) ) )
      candidate = compact;
    else if ( candidate.isBlank() || candidate.equals( getSuffix() ) )
      candidate = "";
    else
    {
      boolean firstNumber = getText().isEmpty() && isAllowed( candidate );
      boolean recovery = !m_valid && candidate.replaceAll( "\\s+", "" ).matches( "[0-9]*\\.?[0-9]*[SMHdwmy]?" );
      if ( !firstNumber && !recovery )
      {
        // ordinary numeric edits retain the inherited input filter and text undo behaviour
        super.replaceText( start, end, text );
        return;
      }
    }

    // apply suffix changes outside JavaFX's replacement operation to keep its edit indexes valid
    setText( candidate );
    positionCaret( Math.min( start + text.length(), numberEnd() ) );
  }

  /****************************************** setValue *******************************************/
  @Override
  public void setValue( Object value )
  {
    if ( value instanceof String text )
    {
      String compact = text.replaceAll( "\\s+", "" );
      if ( compact.length() == 1 && Unit.fromChar( compact.charAt( 0 ) ) != null )
      {
        Unit unit = Unit.fromChar( compact.charAt( 0 ) );
        if ( m_workTarget )
        {
          String current = getText();
          Unit visibleUnit = current == null || current.isEmpty() ? null
              : Unit.fromChar( current.charAt( current.length() - 1 ) );
          if ( !isWorkUnit( unit ) || visibleUnit != null && !isWorkUnit( visibleUnit ) )
          {
            // replace the visible suffix during Work validation or recovery, keeping its amount
            setText( getValue().replaceFirst( "[SMHdwmy]$", "" ) + unit.abbreviation() );
            positionCaret( numberEnd() );
            return;
          }
        }

        // a supported shortcut retains blank and changes the unit of a copy of the last valid span
        m_unit = unit;
        TimeSpan changed = TimeSpan.copyOf( m_span );
        if ( changed != null )
        {
          try
          {
            changed.setUnit( m_unit );
          }
          catch ( IllegalArgumentException exception )
          {
            // display the attempted unit so the field reports the overflow and can recover on Escape
            String previous = m_span.toString();
            setText( previous.substring( 0, previous.length() - 1 ) + m_unit.abbreviation() );
            positionCaret( numberEnd() );
            return;
          }
        }
        value = changed;
      }
      else
      {
        setText( compact );
        return;
      }
    }

    if ( value instanceof TimeSpan span )
    {
      if ( !m_workTarget || isWorkUnit( span.getUnit() ) )
        m_unit = span.getUnit();
      setText( span.toString() );
    }
    else
    {
      // the inherited spin control supplies a numeric value with its own rounding behaviour
      m_format.setMaximumFractionDigits( m_unit == Unit.SECONDS ? 0 : 2 );
      setText( value == null ? "" : m_format.format( value ) + " " + m_unit.abbreviation() );
    }
    positionCaret( numberEnd() );
  }

  /***************************************** changeValue *****************************************/
  @Override
  public void changeValue( double delta )
  {
    // the first spin in either direction starts a blank value at one
    if ( m_valid && m_span == null )
      setValue( TimeSpan.ofQuantity( m_unit == Unit.SECONDS ? 1 : 100, m_unit ) );
    else
      super.changeValue( delta );
  }

  /**************************************** isValueValid *****************************************/
  public boolean isValueValid()
  {
    // blank is valid; malformed text must not commit the saved recovery value
    return m_valid;
  }

  /***************************************** getTimeSpan *****************************************/
  public TimeSpan getTimeSpan()
  {
    // copy mutable values so callers and undo commands cannot change the editor's saved value
    return TimeSpan.copyOf( m_span );
  }
}
